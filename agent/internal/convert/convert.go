// Package convert turns Office documents into PDF using an external converter
// (LibreOffice/soffice) when available. It is used by the optional /convert API.
package convert

import (
	"context"
	"errors"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"time"
)

var (
	// ErrUnsupported is returned for file types the converter does not handle.
	ErrUnsupported = errors.New("unsupported document type for conversion")
	// ErrUnavailable means no converter program was found on this PC.
	ErrUnavailable = errors.New("no Office-to-PDF converter found (install LibreOffice)")
	// ErrTooLarge is returned when the input exceeds the configured limit.
	ErrTooLarge = errors.New("file is too large to convert")
	// ErrEmpty is returned when the input has no bytes.
	ErrEmpty = errors.New("file is empty")
)

// MaxBytes is the default maximum accepted input size (50 MB).
const MaxBytes int64 = 50 << 20

// SupportedExt reports whether a file extension can be converted to PDF.
func SupportedExt(name string) bool {
	switch strings.ToLower(filepath.Ext(strings.TrimSpace(name))) {
	case ".doc", ".docx", ".odt", ".rtf", ".txt",
		".xls", ".xlsx", ".ods", ".csv",
		".ppt", ".pptx", ".odp":
		return true
	default:
		return false
	}
}

// Request describes one conversion.
type Request struct {
	FileName string
	Bytes    int64
}

// Result is a successful conversion.
type Result struct {
	PDF      []byte
	FileName string
}

// Converter turns office documents into PDF bytes.
type Converter interface {
	Convert(ctx context.Context, req Request, r io.Reader) (Result, error)
	Available() bool
}

// CommandRunner executes a command. It exists for tests.
type CommandRunner func(ctx context.Context, name string, args ...string) error

// LookPath finds an executable. It exists for tests.
type LookPath func(file string) (string, error)

// OfficeConverter uses LibreOffice (soffice) in headless mode.
type OfficeConverter struct {
	MaxInputBytes int64
	LookPath      LookPath
	Run           CommandRunner
	Now           func() time.Time
}

func NewOfficeConverter() *OfficeConverter {
	return &OfficeConverter{
		MaxInputBytes: MaxBytes,
		LookPath:      exec.LookPath,
		Run:           defaultRun,
		Now:           time.Now,
	}
}

func (c *OfficeConverter) maxBytes() int64 {
	if c == nil || c.MaxInputBytes <= 0 {
		return MaxBytes
	}
	return c.MaxInputBytes
}

func (c *OfficeConverter) lookPath() LookPath {
	if c != nil && c.LookPath != nil {
		return c.LookPath
	}
	return exec.LookPath
}

func (c *OfficeConverter) run() CommandRunner {
	if c != nil && c.Run != nil {
		return c.Run
	}
	return defaultRun
}

func (c *OfficeConverter) now() time.Time {
	if c != nil && c.Now != nil {
		return c.Now()
	}
	return time.Now()
}

func defaultRun(ctx context.Context, name string, args ...string) error {
	cmd := exec.CommandContext(ctx, name, args...)
	out, err := cmd.CombinedOutput()
	if err != nil {
		msg := strings.TrimSpace(string(out))
		if msg == "" {
			msg = err.Error()
		}
		return fmt.Errorf("converter failed: %s", msg)
	}
	return nil
}

func (c *OfficeConverter) Available() bool {
	_, ok := c.findSoffice()
	return ok
}

func (c *OfficeConverter) findSoffice() (string, bool) {
	lp := c.lookPath()
	for _, name := range []string{"soffice", "libreoffice"} {
		if p, err := lp(name); err == nil && strings.TrimSpace(p) != "" {
			return p, true
		}
	}
	for _, p := range commonSofficePaths() {
		if st, err := os.Stat(p); err == nil && !st.IsDir() {
			return p, true
		}
	}
	return "", false
}

func commonSofficePaths() []string {
	if runtime.GOOS == "windows" {
		return []string{
			`C:\Program Files\LibreOffice\program\soffice.exe`,
			`C:\Program Files (x86)\LibreOffice\program\soffice.exe`,
		}
	}
	return []string{
		"/usr/bin/soffice",
		"/usr/local/bin/soffice",
		"/snap/bin/libreoffice",
		"/Applications/LibreOffice.app/Contents/MacOS/soffice",
	}
}

func (c *OfficeConverter) Convert(ctx context.Context, req Request, r io.Reader) (Result, error) {
	name := strings.TrimSpace(filepath.Base(req.FileName))
	if name == "" || name == "." || name == string(filepath.Separator) {
		name = "document"
	}
	if !SupportedExt(name) {
		return Result{}, ErrUnsupported
	}
	soffice, ok := c.findSoffice()
	if !ok {
		return Result{}, ErrUnavailable
	}

	work, err := os.MkdirTemp("", "docstudio-convert-*")
	if err != nil {
		return Result{}, fmt.Errorf("create temp dir: %w", err)
	}
	defer os.RemoveAll(work)

	inputName := "input" + strings.ToLower(filepath.Ext(name))
	inputPath := filepath.Join(work, inputName)
	f, err := os.Create(inputPath)
	if err != nil {
		return Result{}, fmt.Errorf("create input file: %w", err)
	}
	limit := c.maxBytes()
	n, copyErr := io.Copy(f, io.LimitReader(r, limit+1))
	closeErr := f.Close()
	if copyErr != nil {
		return Result{}, fmt.Errorf("read input: %w", copyErr)
	}
	if closeErr != nil {
		return Result{}, fmt.Errorf("save input: %w", closeErr)
	}
	if n == 0 {
		return Result{}, ErrEmpty
	}
	if n > limit {
		return Result{}, ErrTooLarge
	}

	outDir := filepath.Join(work, "out")
	if err := os.MkdirAll(outDir, 0o755); err != nil {
		return Result{}, fmt.Errorf("create output dir: %w", err)
	}
	args := []string{"--headless", "--nologo", "--nofirststartwizard", "--norestore", "--convert-to", "pdf", "--outdir", outDir, inputPath}
	if err := c.run()(ctx, soffice, args...); err != nil {
		return Result{}, err
	}

	pdfPath := filepath.Join(outDir, strings.TrimSuffix(inputName, filepath.Ext(inputName))+".pdf")
	pdf, err := os.ReadFile(pdfPath)
	if err != nil {
		return Result{}, fmt.Errorf("converted PDF not found: %w", err)
	}
	if len(pdf) == 0 {
		return Result{}, fmt.Errorf("converted PDF is empty")
	}
	outName := strings.TrimSuffix(name, filepath.Ext(name)) + ".pdf"
	return Result{PDF: pdf, FileName: outName}, nil
}
