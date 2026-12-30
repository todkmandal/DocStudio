// Package printer discovers operating-system printers and submits PDF files to
// them. Windows prints through SumatraPDF (preferred), Ghostscript or the
// shell PDF association; Linux prints through CUPS (lp/lpstat).
package printer

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"os/exec"
	"path/filepath"
	"strings"
	"time"
)

// Info describes a printer installed on the PC.
type Info struct {
	Name      string `json:"name"`
	IsDefault bool   `json:"isDefault"`
	Status    string `json:"status,omitempty"`
	Driver    string `json:"driver,omitempty"`
	Port      string `json:"port,omitempty"`
}

// Request is a single PDF print job.
type Request struct {
	JobID    string
	Title    string
	Printer  string // empty means the system default printer
	FilePath string
	Copies   int
	Duplex   bool
	Color    bool
	Paper    string // e.g. "A4"; empty keeps the printer default
}

// Backend is a platform print implementation.
type Backend interface {
	// Name identifies the backend (for logs and diagnostics).
	Name() string
	// List returns the installed printers.
	List(ctx context.Context) ([]Info, error)
	// Print sends req.FilePath (PDF) to the printer.
	Print(ctx context.Context, req Request) error
}

type commandRunner func(ctx context.Context, name string, args ...string) ([]byte, error)

// NormalizeCopies turns any value below 1 into 1.
func NormalizeCopies(copies int) int {
	if copies < 1 {
		return 1
	}
	return copies
}

// runCommand executes a command with a timeout and returns stdout. On failure
// the error includes stderr (or stdout when stderr is empty).
func runCommand(ctx context.Context, name string, args ...string) ([]byte, error) {
	cctx, cancel := context.WithTimeout(ctx, 90*time.Second)
	defer cancel()
	cmd := exec.CommandContext(cctx, name, args...)
	var stdout, stderr bytes.Buffer
	cmd.Stdout = &stdout
	cmd.Stderr = &stderr
	err := cmd.Run()
	if err == nil {
		return stdout.Bytes(), nil
	}
	if errors.Is(cctx.Err(), context.DeadlineExceeded) {
		return stdout.Bytes(), fmt.Errorf("%s timed out", filepath.Base(name))
	}
	msg := strings.TrimSpace(stderr.String())
	if msg == "" {
		msg = strings.TrimSpace(stdout.String())
	}
	msg = truncate(strings.Join(strings.Fields(msg), " "), 500)
	if msg == "" {
		return stdout.Bytes(), fmt.Errorf("%s: %w", filepath.Base(name), err)
	}
	return stdout.Bytes(), fmt.Errorf("%s: %w: %s", filepath.Base(name), err, msg)
}

func truncate(s string, max int) string {
	runes := []rune(s)
	if len(runes) <= max {
		return s
	}
	return string(runes[:max]) + "…"
}
