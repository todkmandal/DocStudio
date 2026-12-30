package printer

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
)

// Windows prints PDFs using the best available tool:
//  1. SumatraPDF (recommended: supports printer, copies, duplex, paper, colour),
//  2. Ghostscript's mswinpr2 device,
//  3. the shell PDF association (`Start-Process -Verb PrintTo`) as a fallback.
type Windows struct {
	run         commandRunner
	look        func(string) (string, error)
	powershell  string
	sumatra     string
	ghostscript string
}

// WindowsOptions allows overriding detected tools (used by flags and tests).
type WindowsOptions struct {
	SumatraPath string
	Ghostscript string
	Runner      commandRunner
	LookPath    func(string) (string, error)
	PowerShell  string
}

// NewWindows builds a Windows backend, auto-detecting SumatraPDF and Ghostscript.
func NewWindows(opts WindowsOptions) *Windows {
	w := &Windows{
		run:        opts.Runner,
		look:       opts.LookPath,
		powershell: opts.PowerShell,
	}
	if w.run == nil {
		w.run = runCommand
	}
	if w.look == nil {
		w.look = exec.LookPath
	}
	if w.powershell == "" {
		w.powershell = "powershell.exe"
	}
	w.sumatra = w.resolveSumatra(opts.SumatraPath)
	w.ghostscript = w.resolveGhostscript(opts.Ghostscript)
	return w
}

func (w *Windows) resolveSumatra(explicit string) string {
	if p := strings.TrimSpace(explicit); p != "" {
		return p
	}
	for _, name := range []string{"SumatraPDF.exe", "SumatraPDF"} {
		if p, err := w.look(name); err == nil && strings.TrimSpace(p) != "" {
			return p
		}
	}
	candidates := make([]string, 0, 3)
	if dir := os.Getenv("ProgramFiles"); dir != "" {
		candidates = append(candidates, filepath.Join(dir, "SumatraPDF", "SumatraPDF.exe"))
	}
	if dir := os.Getenv("ProgramFiles(x86)"); dir != "" {
		candidates = append(candidates, filepath.Join(dir, "SumatraPDF", "SumatraPDF.exe"))
	}
	if dir := os.Getenv("LOCALAPPDATA"); dir != "" {
		candidates = append(candidates, filepath.Join(dir, "SumatraPDF", "SumatraPDF.exe"))
	}
	for _, c := range candidates {
		if info, err := os.Stat(c); err == nil && !info.IsDir() {
			return c
		}
	}
	return ""
}

func (w *Windows) resolveGhostscript(explicit string) string {
	if p := strings.TrimSpace(explicit); p != "" {
		return p
	}
	for _, name := range []string{"gswin64c.exe", "gswin64c", "gswin32c.exe", "gswin32c", "gs"} {
		if p, err := w.look(name); err == nil && strings.TrimSpace(p) != "" {
			return p
		}
	}
	patterns := make([]string, 0, 2)
	if dir := os.Getenv("ProgramFiles"); dir != "" {
		patterns = append(patterns, filepath.Join(dir, "gs", "gs*", "bin", "gswin64c.exe"))
	}
	if dir := os.Getenv("ProgramFiles(x86)"); dir != "" {
		patterns = append(patterns, filepath.Join(dir, "gs", "gs*", "bin", "gswin64c.exe"))
	}
	for _, pattern := range patterns {
		matches, err := filepath.Glob(pattern)
		if err == nil && len(matches) > 0 {
			sort.Strings(matches)
			return matches[len(matches)-1]
		}
	}
	return ""
}

func (w *Windows) Name() string { return "windows-pdf" }

const windowsPrinterScript = `$ErrorActionPreference = 'Stop'; ` +
	`@(Get-CimInstance Win32_Printer | Select-Object Name, Default, PrinterStatus, DriverName, PortName) | ConvertTo-Json -Compress`

func (w *Windows) List(ctx context.Context) ([]Info, error) {
	out, err := w.run(ctx, w.powershell, "-NoProfile", "-NonInteractive", "-Command", windowsPrinterScript)
	if err != nil {
		return nil, err
	}
	infos, err := ParseWindowsPrinters(out)
	if err != nil {
		return nil, err
	}
	sort.SliceStable(infos, func(i, j int) bool {
		if infos[i].IsDefault != infos[j].IsDefault {
			return infos[i].IsDefault
		}
		return strings.ToLower(infos[i].Name) < strings.ToLower(infos[j].Name)
	})
	return infos, nil
}

type winPrinterRaw struct {
	Name          string `json:"Name"`
	Default       bool   `json:"Default"`
	PrinterStatus int    `json:"PrinterStatus"`
	DriverName    string `json:"DriverName"`
	PortName      string `json:"PortName"`
}

// ParseWindowsPrinters parses the JSON emitted by windowsPrinterScript. It
// accepts both a single object and an array of objects.
func ParseWindowsPrinters(data []byte) ([]Info, error) {
	trimmed := bytes.TrimSpace(data)
	if len(trimmed) == 0 {
		return []Info{}, nil
	}
	if trimmed[0] != '[' {
		wrapped := make([]byte, 0, len(trimmed)+2)
		wrapped = append(wrapped, '[')
		wrapped = append(wrapped, trimmed...)
		wrapped = append(wrapped, ']')
		trimmed = wrapped
	}
	var raw []winPrinterRaw
	if err := json.Unmarshal(trimmed, &raw); err != nil {
		return nil, fmt.Errorf("parse printer list: %w", err)
	}
	infos := make([]Info, 0, len(raw))
	for _, r := range raw {
		name := strings.TrimSpace(r.Name)
		if name == "" {
			continue
		}
		infos = append(infos, Info{
			Name:      name,
			IsDefault: r.Default,
			Status:    WindowsStatusName(r.PrinterStatus),
			Driver:    strings.TrimSpace(r.DriverName),
			Port:      strings.TrimSpace(r.PortName),
		})
	}
	return infos, nil
}

// WindowsStatusName maps Win32_Printer.PrinterStatus codes to short labels.
func WindowsStatusName(code int) string {
	switch code {
	case 3:
		return "idle"
	case 4:
		return "printing"
	case 5:
		return "warming-up"
	case 6:
		return "stopped"
	case 7:
		return "offline"
	case 8:
		return "paused"
	case 9:
		return "error"
	case 10:
		return "busy"
	case 11:
		return "not-available"
	case 12:
		return "waiting"
	case 13:
		return "processing"
	case 14:
		return "initializing"
	case 15:
		return "power-save"
	case 16:
		return "pending-deletion"
	case 17:
		return "io-active"
	case 18:
		return "manual-feed"
	default:
		return "unknown"
	}
}

func (w *Windows) Print(ctx context.Context, req Request) error {
	switch {
	case w.sumatra != "":
		_, err := w.run(ctx, w.sumatra, SumatraArgs(req)...)
		return err
	case w.ghostscript != "":
		_, err := w.run(ctx, w.ghostscript, GhostscriptArgs(req)...)
		return err
	default:
		_, err := w.run(ctx, w.powershell, "-NoProfile", "-NonInteractive", "-Command", WindowsFallbackScript(req))
		return err
	}
}

// SumatraArgs builds SumatraPDF arguments for a print job.
func SumatraArgs(req Request) []string {
	args := make([]string, 0, 8)
	if printer := strings.TrimSpace(req.Printer); printer != "" {
		args = append(args, "-print-to", printer)
	} else {
		args = append(args, "-print-to-default")
	}
	args = append(args, "-print-settings", SumatraPrintSettings(req))
	args = append(args, "-silent", req.FilePath)
	return args
}

// SumatraPrintSettings builds the value for SumatraPDF's -print-settings.
func SumatraPrintSettings(req Request) string {
	parts := make([]string, 0, 5)
	if copies := NormalizeCopies(req.Copies); copies > 1 {
		parts = append(parts, strconv.Itoa(copies)+"x")
	}
	if req.Duplex {
		parts = append(parts, "duplexshort")
	} else {
		parts = append(parts, "simplex")
	}
	if paper := strings.TrimSpace(req.Paper); paper != "" {
		parts = append(parts, "paper="+paper)
	}
	if req.Color {
		parts = append(parts, "color")
	} else {
		parts = append(parts, "monochrome")
	}
	return strings.Join(parts, ", ")
}

// GhostscriptArgs builds arguments for Ghostscript's mswinpr2 device. The
// device always uses the printer's default paper, duplex and colour settings.
func GhostscriptArgs(req Request) []string {
	printer := strings.TrimSpace(req.Printer)
	return []string{
		"-q", "-dNOPAUSE", "-dBATCH", "-dSAFER",
		"-sDEVICE=mswinpr2",
		"-dNoCancel",
		"-dNumCopies=" + strconv.Itoa(NormalizeCopies(req.Copies)),
		"-sOutputFile=%printer%" + printer,
		req.FilePath,
	}
}

// WindowsFallbackScript prints through the shell's PDF association. It is only
// used when neither SumatraPDF nor Ghostscript is installed and is best effort.
func WindowsFallbackScript(req Request) string {
	verb := "PrintTo"
	argList := " -ArgumentList " + psQuote(strings.TrimSpace(req.Printer))
	if strings.TrimSpace(req.Printer) == "" {
		verb = "Print"
		argList = ""
	}
	return fmt.Sprintf(
		"$ErrorActionPreference='Stop'; Start-Process -FilePath %s -Verb %s%s -WindowStyle Hidden",
		psQuote(req.FilePath), verb, argList,
	)
}

func psQuote(s string) string {
	return "'" + strings.ReplaceAll(s, "'", "''") + "'"
}
