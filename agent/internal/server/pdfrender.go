package server

import (
	"bytes"
	"context"
	"crypto/rand"
	"encoding/hex"
	"fmt"
	"image"
	_ "image/png"
	"io"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"time"
)

// PDF page rendering for the PC editor: the shop PC turns each PDF page into
// a PNG (via Ghostscript) so pages can be edited, rearranged, merged and
// printed from the browser editor just like photos. Sessions are short-lived
// temp directories; nothing is kept after the sweep.

type pdfPageInfo struct {
	Index    int     `json:"index"`
	WidthMm  float64 `json:"widthMm"`
	HeightMm float64 `json:"heightMm"`
}

type pdfSession struct {
	dir     string
	pages   []pdfPageInfo
	created time.Time
}

const pdfRenderDPI = 150

func (s *Server) sweepPdfSessionsLocked() {
	if s.pdfSessions == nil {
		s.pdfSessions = map[string]*pdfSession{}
	}
	cutoff := time.Now().Add(-30 * time.Minute)
	for id, session := range s.pdfSessions {
		if session.created.Before(cutoff) {
			_ = os.RemoveAll(session.dir)
			delete(s.pdfSessions, id)
		}
	}
}

func (s *Server) ghostscriptExe() string {
	if s.ghostscriptPath != "" {
		if _, err := os.Stat(s.ghostscriptPath); err == nil {
			return s.ghostscriptPath
		}
	}
	for _, name := range []string{"gswin64c", "gs", "ghostscript"} {
		if path, err := exec.LookPath(name); err == nil {
			return path
		}
	}
	for _, pattern := range []string{
		`C:\Program Files\gs\*\bin\gswin64c.exe`,
		`C:\Program Files (x86)\gs\*\bin\gswin32c.exe`,
	} {
		if matches, _ := filepath.Glob(pattern); len(matches) > 0 {
			sort.Strings(matches)
			return matches[len(matches)-1]
		}
	}
	return ""
}

func (s *Server) handlePdfRender(w http.ResponseWriter, r *http.Request) {
	gs := s.ghostscriptExe()
	if gs == "" {
		writeError(w, http.StatusServiceUnavailable, "Ghostscript (gswin64c) is not installed on this PC. Install Ghostscript, then PDF pages can be imported here. PDFs can still be sent straight to print.")
		return
	}
	if r.Body == nil {
		writeError(w, http.StatusBadRequest, "missing PDF body")
		return
	}
	r.Body = http.MaxBytesReader(w, r.Body, 25<<20+(1<<20))
	data, err := io.ReadAll(r.Body)
	if err != nil {
		writeError(w, http.StatusRequestEntityTooLarge, "PDF too large (max 25 MB)")
		return
	}
	if len(data) < 5 || string(data[:5]) != "%PDF-" {
		writeError(w, http.StatusBadRequest, "ye PDF file nahi hai")
		return
	}

	dir, err := os.MkdirTemp("", "docstudio-pdf-*")
	if err != nil {
		writeError(w, http.StatusInternalServerError, "temp folder nahi ban paya: "+err.Error())
		return
	}
	cleanupOnFail := true
	defer func() {
		if cleanupOnFail {
			_ = os.RemoveAll(dir)
		}
	}()

	inputPath := filepath.Join(dir, "input.pdf")
	if err := os.WriteFile(inputPath, data, 0o600); err != nil {
		writeError(w, http.StatusInternalServerError, "PDF save nahi ho paya: "+err.Error())
		return
	}
	outPattern := filepath.Join(dir, "page-%03d.png")
	ctx, cancel := context.WithTimeout(r.Context(), 2*time.Minute)
	defer cancel()
	cmd := exec.CommandContext(ctx, gs,
		"-dSAFER", "-dBATCH", "-dNOPAUSE",
		"-sDEVICE=pngalpha",
		fmt.Sprintf("-r%d", pdfRenderDPI),
		"-sOutputFile="+outPattern,
		inputPath,
	)
	var stderr bytes.Buffer
	cmd.Stderr = &stderr
	if err := cmd.Run(); err != nil {
		msg := strings.TrimSpace(stderr.String())
		if len(msg) > 300 {
			msg = msg[len(msg)-300:]
		}
		writeError(w, http.StatusInternalServerError, "PDF pages render nahi ho paye: "+msg)
		return
	}

	entries, err := os.ReadDir(dir)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "rendered pages nahi mile: "+err.Error())
		return
	}
	var files []string
	for _, entry := range entries {
		if strings.HasPrefix(entry.Name(), "page-") && strings.HasSuffix(entry.Name(), ".png") {
			files = append(files, entry.Name())
		}
	}
	sort.Strings(files)
	if len(files) == 0 {
		writeError(w, http.StatusUnprocessableEntity, "PDF se koi page nahi mila")
		return
	}
	if len(files) > 60 {
		files = files[:60]
	}

	pages := make([]pdfPageInfo, 0, len(files))
	for i, name := range files {
		info := pdfPageInfo{Index: i}
		if f, ferr := os.Open(filepath.Join(dir, name)); ferr == nil {
			if cfg, _, derr := image.DecodeConfig(f); derr == nil && cfg.Width > 0 {
				info.WidthMm = float64(cfg.Width) / pdfRenderDPI * 25.4
				info.HeightMm = float64(cfg.Height) / pdfRenderDPI * 25.4
			}
			_ = f.Close()
		}
		pages = append(pages, info)
	}

	random := make([]byte, 12)
	if _, err := rand.Read(random); err != nil {
		writeError(w, http.StatusInternalServerError, "session id nahi ban paya")
		return
	}
	id := hex.EncodeToString(random)

	s.pdfMu.Lock()
	s.sweepPdfSessionsLocked()
	s.pdfSessions[id] = &pdfSession{dir: dir, pages: pages, created: time.Now()}
	s.pdfMu.Unlock()
	cleanupOnFail = false

	writeJSON(w, http.StatusOK, map[string]any{"id": id, "pages": pages})
}

func (s *Server) handlePdfPage(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	pageIndex, err := strconv.Atoi(strings.TrimSuffix(r.PathValue("page"), ".png"))
	if err != nil || pageIndex < 0 {
		writeError(w, http.StatusBadRequest, "galat page number")
		return
	}
	s.pdfMu.Lock()
	session := s.pdfSessions[id]
	s.pdfMu.Unlock()
	if session == nil || pageIndex >= len(session.pages) {
		writeError(w, http.StatusNotFound, "PDF session ya page nahi mila (dobara import karo)")
		return
	}
	name := fmt.Sprintf("page-%03d.png", pageIndex+1)
	path := filepath.Join(session.dir, name)
	data, err := os.ReadFile(path)
	if err != nil {
		writeError(w, http.StatusNotFound, "page file nahi mili")
		return
	}
	w.Header().Set("Content-Type", "image/png")
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Content-Length", strconv.Itoa(len(data)))
	w.WriteHeader(http.StatusOK)
	_, _ = w.Write(data)
}
