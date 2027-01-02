// Package server exposes the agent's HTTP API. Every endpoint except /ping
// and /healthz requires the pairing token in the X-DocStudio-Token header (or
// as an Authorization: Bearer token).
package server

import (
	"context"
	"crypto/subtle"
	"encoding/json"
	"errors"
	"io"
	"mime"
	"mime/multipart"
	"net/http"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"

	"docstudio.local/agent/internal/convert"
	"docstudio.local/agent/internal/jobs"
	"docstudio.local/agent/internal/printer"
	"docstudio.local/agent/internal/relay"
	"docstudio.local/agent/internal/software"
	"docstudio.local/agent/internal/version"
)

// InboxService lists, downloads and deletes Received files through the relay.
// *relay.Client implements it.
type InboxService interface {
	ListInbox(ctx context.Context) ([]relay.InboxItem, error)
	DownloadInbox(ctx context.Context, id string) (relay.InboxFile, error)
	DeleteInbox(ctx context.Context, id string) error
}

// Options configures a Server.
type Options struct {
	Token    string
	Name     string
	Platform string
	Version  string
	// Port is the agent HTTP port, used to build pairing payloads.
	Port int
	// GhostscriptPath optionally points at gswin64c for PDF page rendering.
	GhostscriptPath string
	Manager         *jobs.Manager
	PrinterList     func(ctx context.Context) ([]printer.Info, error)
	Converter       convert.Converter
	// Inbox proxies the shop's relay Received-files inbox (optional).
	Inbox InboxService
	// SavedPrinter returns the shop default printer saved on this PC.
	SavedPrinter func() string
	// SetSavedPrinter persists the shop default printer (optional).
	SetSavedPrinter func(name string) error
	// Software serves/installs the agent executable (optional).
	Software *software.Service
}

// Server implements the agent HTTP API.
type Server struct {
	token           string
	name            string
	platform        string
	version         string
	port            int
	ghostscriptPath string
	pdfMu           sync.Mutex
	pdfSessions     map[string]*pdfSession
	manager         *jobs.Manager
	printers        func(ctx context.Context) ([]printer.Info, error)
	converter       convert.Converter
	inbox           InboxService
	saved           func() string
	setSaved        func(name string) error
	software        *software.Service
}

// New builds a Server from opts.
func New(opts Options) *Server {
	s := &Server{
		token:           opts.Token,
		name:            opts.Name,
		platform:        opts.Platform,
		version:         opts.Version,
		manager:         opts.Manager,
		printers:        opts.PrinterList,
		converter:       opts.Converter,
		inbox:           opts.Inbox,
		saved:           opts.SavedPrinter,
		setSaved:        opts.SetSavedPrinter,
		software:        opts.Software,
		port:            opts.Port,
		ghostscriptPath: opts.GhostscriptPath,
		pdfSessions:     map[string]*pdfSession{},
	}
	if s.version == "" {
		s.version = version.Version
	}
	if s.platform == "" {
		s.platform = "unknown"
	}
	if s.name == "" {
		s.name = "DocStudio PC"
	}
	if s.printers == nil {
		s.printers = func(context.Context) ([]printer.Info, error) { return []printer.Info{}, nil }
	}
	return s
}

// Handler returns the HTTP handler with all routes registered.
func (s *Server) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /healthz", s.handleHealth)
	mux.HandleFunc("GET /api/v1/ping", s.handlePing)
	// PC editor web UI (static page from the embedded files; the APIs it
	// calls still require the pairing token).
	mux.HandleFunc("GET /editor", s.handleEditorRoot)
	mux.HandleFunc("GET /editor/", s.handleEditor)
	mux.HandleFunc("GET /api/v1/printers", s.requireToken(s.handlePrinters))
	mux.HandleFunc("PUT /api/v1/printers/default", s.requireToken(s.handleSetDefaultPrinter))
	mux.HandleFunc("POST /api/v1/convert", s.requireToken(s.handleConvert))
	mux.HandleFunc("POST /api/v1/jobs", s.requireToken(s.handleCreateJob))
	mux.HandleFunc("GET /api/v1/jobs", s.requireToken(s.handleListJobs))
	mux.HandleFunc("GET /api/v1/jobs/{id}", s.requireToken(s.handleGetJob))
	mux.HandleFunc("DELETE /api/v1/jobs/{id}", s.requireToken(s.handleDeleteJob))
	mux.HandleFunc("GET /api/v1/inbox", s.requireToken(s.handleListInbox))
	mux.HandleFunc("GET /api/v1/inbox/{id}/file", s.requireToken(s.handleInboxFile))
	mux.HandleFunc("DELETE /api/v1/inbox/{id}", s.requireToken(s.handleDeleteInbox))
	mux.HandleFunc("GET /api/v1/software", s.requireToken(s.handleSoftware))
	mux.HandleFunc("GET /api/v1/software/download", s.requireToken(s.handleSoftwareDownload))
	mux.HandleFunc("POST /api/v1/software/install", s.requireToken(s.handleSoftwareInstall))
	// Mobile pairing: PC editor shows the QR/payload, the app connects from it.
	mux.HandleFunc("GET /api/v1/pairing-code", s.requireToken(s.handlePairingCode))
	mux.HandleFunc("GET /api/v1/pair-qr.png", s.requireToken(s.handlePairingQr))
	// PDF page rendering for the PC editor (Ghostscript on the shop PC).
	mux.HandleFunc("POST /api/v1/pdf-render", s.requireToken(s.handlePdfRender))
	mux.HandleFunc("GET /api/v1/pdf-render/{id}/{page}", s.requireToken(s.handlePdfPage))
	return mux
}

func (s *Server) requireToken(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		provided := strings.TrimSpace(r.Header.Get("X-DocStudio-Token"))
		if provided == "" {
			h := strings.TrimSpace(r.Header.Get("Authorization"))
			if len(h) > 7 && strings.EqualFold(h[:7], "Bearer ") {
				provided = strings.TrimSpace(h[7:])
			}
		}
		if s.token == "" || subtle.ConstantTimeCompare([]byte(provided), []byte(s.token)) != 1 {
			writeError(w, http.StatusUnauthorized, "invalid or missing pairing token")
			return
		}
		next(w, r)
	}
}

type pingResponse struct {
	Service      string `json:"service"`
	Version      string `json:"version"`
	Protocol     int    `json:"protocol"`
	Name         string `json:"name"`
	Platform     string `json:"platform"`
	AuthRequired bool   `json:"authRequired"`
}

func (s *Server) handleHealth(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "text/plain; charset=utf-8")
	w.WriteHeader(http.StatusOK)
	_, _ = io.WriteString(w, "ok\n")
}

func (s *Server) handlePing(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, pingResponse{
		Service:      "docstudio-agent",
		Version:      s.version,
		Protocol:     version.Protocol,
		Name:         s.name,
		Platform:     s.platform,
		AuthRequired: true,
	})
}

type printerListResponse struct {
	Printers []printer.Info `json:"printers"`
	Default  string         `json:"default"`
	// Saved is the shop default printer chosen from the app (wired or Wi-Fi).
	Saved string `json:"saved,omitempty"`
}

func (s *Server) handlePrinters(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	list, err := s.printers(ctx)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "Could not list printers: "+err.Error())
		return
	}
	if list == nil {
		list = []printer.Info{}
	}
	saved := s.savedPrinterName()
	def := ""
	if saved != "" {
		for _, p := range list {
			if p.Name == saved {
				def = saved
				break
			}
		}
	}
	if def == "" {
		for _, p := range list {
			if p.IsDefault {
				def = p.Name
				break
			}
		}
	}
	if def == "" && len(list) == 1 {
		def = list[0].Name
	}
	writeJSON(w, http.StatusOK, printerListResponse{Printers: list, Default: def, Saved: saved})
}

func (s *Server) savedPrinterName() string {
	if s.saved == nil {
		return ""
	}
	return strings.TrimSpace(s.saved())
}

type setDefaultPrinterRequest struct {
	Name string `json:"name"`
}

// handleSetDefaultPrinter saves the shop default printer used for every job
// that does not name a printer explicitly (LAN, relay/QR and USB inbox).
func (s *Server) handleSetDefaultPrinter(w http.ResponseWriter, r *http.Request) {
	if r.Body != nil {
		r.Body = http.MaxBytesReader(w, r.Body, 64<<10)
	}
	name := strings.TrimSpace(r.URL.Query().Get("name"))
	if name == "" && r.Body != nil {
		var body setDefaultPrinterRequest
		if err := json.NewDecoder(io.LimitReader(r.Body, 32<<10)).Decode(&body); err == nil {
			name = strings.TrimSpace(body.Name)
		}
	}
	if len([]rune(name)) > 200 {
		writeError(w, http.StatusBadRequest, "printer name is too long")
		return
	}
	if s.setSaved == nil {
		writeError(w, http.StatusServiceUnavailable, "default printer settings are not available")
		return
	}
	if err := s.setSaved(name); err != nil {
		writeError(w, http.StatusInternalServerError, "Could not save the default printer: "+err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"default": name, "saved": name})
}

// ------------------------------------------------------------ received files inbox

func (s *Server) handleListInbox(w http.ResponseWriter, r *http.Request) {
	if s.inbox == nil {
		writeJSON(w, http.StatusOK, map[string]any{"items": []relay.InboxItem{}, "configured": false})
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	items, err := s.inbox.ListInbox(ctx)
	if err != nil {
		writeRelayError(w, err)
		return
	}
	if items == nil {
		items = []relay.InboxItem{}
	}
	writeJSON(w, http.StatusOK, map[string]any{"items": items, "configured": true})
}

func (s *Server) handleInboxFile(w http.ResponseWriter, r *http.Request) {
	if s.inbox == nil {
		writeError(w, http.StatusServiceUnavailable, "The relay is not configured on the PC agent.")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 60*time.Second)
	defer cancel()
	file, err := s.inbox.DownloadInbox(ctx, r.PathValue("id"))
	if err != nil {
		writeRelayError(w, err)
		return
	}
	contentType := strings.TrimSpace(file.ContentType)
	if contentType == "" {
		contentType = "application/octet-stream"
	}
	w.Header().Set("Content-Type", contentType)
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Content-Length", strconv.Itoa(len(file.Data)))
	w.WriteHeader(http.StatusOK)
	_, _ = w.Write(file.Data)
}

func (s *Server) handleDeleteInbox(w http.ResponseWriter, r *http.Request) {
	if s.inbox == nil {
		writeError(w, http.StatusServiceUnavailable, "The relay is not configured on the PC agent.")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	id := r.PathValue("id")
	if err := s.inbox.DeleteInbox(ctx, id); err != nil {
		writeRelayError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"deleted": true, "id": id})
}

func writeRelayError(w http.ResponseWriter, err error) {
	switch relay.StatusCode(err) {
	case http.StatusNotFound:
		writeError(w, http.StatusNotFound, "This file is no longer available. It may have expired after 24 hours.")
	case http.StatusUnauthorized, http.StatusForbidden:
		writeError(w, http.StatusBadGateway, "The PC agent's relay pairing was rejected. Check the relay token in the agent config.")
	default:
		writeError(w, http.StatusBadGateway, "Could not reach the DocStudio relay from the PC agent. Check the PC's internet connection.")
	}
}

// ------------------------------------------------------------ agent software

func (s *Server) handleSoftware(w http.ResponseWriter, r *http.Request) {
	if s.software == nil {
		writeError(w, http.StatusServiceUnavailable, "software service is not available")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"software": s.software.Info()})
}

func (s *Server) handleSoftwareDownload(w http.ResponseWriter, r *http.Request) {
	if s.software == nil {
		writeError(w, http.StatusServiceUnavailable, "software service is not available")
		return
	}
	f, size, err := s.software.Open()
	if err != nil {
		writeError(w, http.StatusNotFound, err.Error())
		return
	}
	defer f.Close()
	w.Header().Set("Content-Type", "application/octet-stream")
	w.Header().Set("Content-Length", strconv.FormatInt(size, 10))
	w.Header().Set("Content-Disposition", `attachment; filename="`+s.software.FileName()+`"`)
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(http.StatusOK)
	_, _ = io.Copy(w, f)
}

func (s *Server) handleSoftwareInstall(w http.ResponseWriter, r *http.Request) {
	if s.software == nil {
		writeError(w, http.StatusServiceUnavailable, "software service is not available")
		return
	}
	if r.Body != nil {
		r.Body = http.MaxBytesReader(w, r.Body, 64<<10)
	}
	printerName := strings.TrimSpace(r.URL.Query().Get("printer"))
	if printerName == "" {
		printerName = strings.TrimSpace(r.FormValue("printer"))
	}
	if printerName == "" && r.Body != nil {
		var body struct {
			Printer string `json:"printer"`
		}
		if err := json.NewDecoder(io.LimitReader(r.Body, 32<<10)).Decode(&body); err == nil {
			printerName = strings.TrimSpace(body.Printer)
		}
	}
	result, err := s.software.Install(printerName)
	if err != nil {
		writeError(w, http.StatusInternalServerError, err.Error())
		return
	}
	if printerName != "" && s.setSaved != nil {
		if err := s.setSaved(printerName); err != nil {
			writeError(w, http.StatusInternalServerError, "Auto-start was set up, but the default printer could not be saved: "+err.Error())
			return
		}
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"installed":      result.Installed,
		"autostart":      result.Autostart,
		"autostartPath":  result.AutostartPath,
		"message":        result.Message,
		"defaultPrinter": printerName,
		"software":       s.software.Info(),
	})
}

const (
	multipartMemory = 8 << 20
	overheadBytes   = 1 << 20
)

func (s *Server) handleCreateJob(w http.ResponseWriter, r *http.Request) {
	if s.manager == nil {
		writeError(w, http.StatusServiceUnavailable, "print service is not available")
		return
	}
	if r.Body == nil {
		writeError(w, http.StatusBadRequest, "missing request body")
		return
	}
	r.Body = http.MaxBytesReader(w, r.Body, jobs.MaxFileBytes+overheadBytes)
	meta := jobs.Meta{Copies: 1, Color: true}
	var reader io.Reader
	mediaType, _, _ := mime.ParseMediaType(r.Header.Get("Content-Type"))
	if strings.HasPrefix(mediaType, "multipart/") {
		if err := r.ParseMultipartForm(multipartMemory); err != nil {
			var maxErr *http.MaxBytesError
			if errors.As(err, &maxErr) {
				writeError(w, http.StatusRequestEntityTooLarge, jobs.ErrTooLarge.Error())
				return
			}
			writeError(w, http.StatusBadRequest, "invalid multipart form: "+err.Error())
			return
		}
		if r.MultipartForm != nil {
			defer func() { _ = r.MultipartForm.RemoveAll() }()
		}
		file, header, err := formFile(r)
		if err != nil {
			writeError(w, http.StatusBadRequest, "missing PDF file field (expected \"file\")")
			return
		}
		defer file.Close()
		reader = file
		if header != nil && header.Filename != "" {
			meta.FileName = filepath.Base(header.Filename)
		}
	} else {
		reader = r.Body
	}

	meta.Title = r.FormValue("title")
	meta.Printer = r.FormValue("printer")
	meta.Paper = r.FormValue("paper")
	meta.Source = r.FormValue("source")
	if meta.Source == "" {
		meta.Source = "api"
	}
	if v := strings.TrimSpace(r.FormValue("copies")); v != "" {
		n, err := strconv.Atoi(v)
		if err != nil {
			writeError(w, http.StatusBadRequest, "copies must be a number")
			return
		}
		meta.Copies = n
	}
	if v := strings.TrimSpace(r.FormValue("duplex")); v != "" {
		b, err := strconv.ParseBool(v)
		if err != nil {
			writeError(w, http.StatusBadRequest, "duplex must be true or false")
			return
		}
		meta.Duplex = b
	}
	if v := strings.TrimSpace(r.FormValue("color")); v != "" {
		b, err := strconv.ParseBool(v)
		if err != nil {
			writeError(w, http.StatusBadRequest, "color must be true or false")
			return
		}
		meta.Color = b
	}
	if fn := strings.TrimSpace(r.FormValue("filename")); fn != "" {
		meta.FileName = filepath.Base(fn)
	}

	job, err := s.manager.Submit(meta, reader)
	if err != nil {
		writeJobError(w, err)
		return
	}
	writeJSON(w, http.StatusCreated, map[string]any{"job": job})
}

func formFile(r *http.Request) (multipart.File, *multipart.FileHeader, error) {
	for _, field := range []string{"file", "document", "pdf"} {
		f, h, err := r.FormFile(field)
		if err == nil {
			return f, h, nil
		}
	}
	return nil, nil, http.ErrMissingFile
}

func (s *Server) handleConvert(w http.ResponseWriter, r *http.Request) {
	if s.converter == nil {
		writeError(w, http.StatusServiceUnavailable, convert.ErrUnavailable.Error())
		return
	}
	if r.Body == nil {
		writeError(w, http.StatusBadRequest, "missing request body")
		return
	}
	max := convert.MaxBytes
	if oc, ok := s.converter.(*convert.OfficeConverter); ok && oc.MaxInputBytes > 0 {
		max = oc.MaxInputBytes
	}
	r.Body = http.MaxBytesReader(w, r.Body, max+overheadBytes)

	fileName := strings.TrimSpace(r.URL.Query().Get("filename"))
	var reader io.Reader
	mediaType, _, _ := mime.ParseMediaType(r.Header.Get("Content-Type"))
	if strings.HasPrefix(mediaType, "multipart/") {
		if err := r.ParseMultipartForm(multipartMemory); err != nil {
			var maxErr *http.MaxBytesError
			if errors.As(err, &maxErr) {
				writeError(w, http.StatusRequestEntityTooLarge, convert.ErrTooLarge.Error())
				return
			}
			writeError(w, http.StatusBadRequest, "invalid multipart form: "+err.Error())
			return
		}
		if r.MultipartForm != nil {
			defer func() { _ = r.MultipartForm.RemoveAll() }()
		}
		file, header, err := formFile(r)
		if err != nil {
			writeError(w, http.StatusBadRequest, "missing file field (expected \"file\")")
			return
		}
		defer file.Close()
		reader = file
		if fileName == "" && header != nil {
			fileName = header.Filename
		}
	} else {
		reader = r.Body
	}
	if strings.TrimSpace(fileName) == "" {
		fileName = "document"
	}

	ctx, cancel := context.WithTimeout(r.Context(), 2*time.Minute)
	defer cancel()
	res, err := s.converter.Convert(ctx, convert.Request{FileName: fileName}, reader)
	if err != nil {
		writeConvertError(w, err)
		return
	}
	w.Header().Set("Content-Type", "application/pdf")
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Content-Disposition", "inline; filename=\""+sanitizeContentDispositionName(res.FileName)+"\"")
	w.Header().Set("X-DocStudio-File-Name", res.FileName)
	w.Header().Set("Content-Length", strconv.Itoa(len(res.PDF)))
	w.WriteHeader(http.StatusOK)
	_, _ = w.Write(res.PDF)
}

func writeConvertError(w http.ResponseWriter, err error) {
	switch {
	case errors.Is(err, convert.ErrUnsupported):
		writeError(w, http.StatusBadRequest, err.Error())
	case errors.Is(err, convert.ErrUnavailable):
		writeError(w, http.StatusServiceUnavailable, err.Error())
	case errors.Is(err, convert.ErrTooLarge):
		writeError(w, http.StatusRequestEntityTooLarge, err.Error())
	case errors.Is(err, convert.ErrEmpty):
		writeError(w, http.StatusBadRequest, err.Error())
	default:
		writeError(w, http.StatusInternalServerError, err.Error())
	}
}

func sanitizeContentDispositionName(name string) string {
	name = filepath.Base(strings.TrimSpace(name))
	if name == "" || name == "." {
		name = "document.pdf"
	}
	var b strings.Builder
	for _, r := range name {
		if r >= 0x20 && r <= 0x7e && r != '"' && r != '\\' && r != ';' {
			b.WriteRune(r)
		} else {
			b.WriteByte('_')
		}
	}
	out := strings.TrimSpace(b.String())
	if out == "" {
		return "document.pdf"
	}
	return out
}

func (s *Server) handleListJobs(w http.ResponseWriter, r *http.Request) {
	if s.manager == nil {
		writeJSON(w, http.StatusOK, map[string]any{"jobs": []jobs.Job{}})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"jobs": s.manager.Store().List()})
}

func (s *Server) handleGetJob(w http.ResponseWriter, r *http.Request) {
	if s.manager == nil {
		writeError(w, http.StatusNotFound, jobs.ErrNotFound.Error())
		return
	}
	job, ok := s.manager.Store().Get(r.PathValue("id"))
	if !ok {
		writeError(w, http.StatusNotFound, jobs.ErrNotFound.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"job": job})
}

func (s *Server) handleDeleteJob(w http.ResponseWriter, r *http.Request) {
	if s.manager == nil {
		writeError(w, http.StatusNotFound, jobs.ErrNotFound.Error())
		return
	}
	job, found, conflict := s.manager.Delete(r.PathValue("id"))
	if !found {
		writeError(w, http.StatusNotFound, jobs.ErrNotFound.Error())
		return
	}
	if conflict {
		writeJSON(w, http.StatusConflict, map[string]any{"error": "job is currently printing", "job": job})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"deleted": true, "job": job})
}

func writeJobError(w http.ResponseWriter, err error) {
	switch {
	case errors.Is(err, jobs.ErrTooLarge):
		writeError(w, http.StatusRequestEntityTooLarge, err.Error())
	case errors.Is(err, jobs.ErrInvalidPDF), errors.Is(err, jobs.ErrBadRequest):
		writeError(w, http.StatusBadRequest, err.Error())
	case errors.Is(err, jobs.ErrQueueFull):
		writeError(w, http.StatusServiceUnavailable, err.Error())
	case errors.Is(err, jobs.ErrNotFound):
		writeError(w, http.StatusNotFound, err.Error())
	case errors.Is(err, jobs.ErrConflict):
		writeError(w, http.StatusConflict, err.Error())
	default:
		writeError(w, http.StatusInternalServerError, err.Error())
	}
}

func writeJSON(w http.ResponseWriter, status int, payload any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(payload)
}

func writeError(w http.ResponseWriter, status int, message string) {
	writeJSON(w, status, map[string]string{"error": message})
}
