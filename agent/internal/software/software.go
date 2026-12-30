// Package software lets the DocStudio Android app inspect, download and
// install the PC agent software running on the shop computer. "Install" enables
// auto-start so the agent comes back after a reboot, and the caller may also
// save a default printer at the same time.
package software

import (
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"runtime"
	"strings"

	"docstudio.local/agent/internal/version"
)

const (
	// Name is the display name of the PC agent software.
	Name = "DocStudio PC Agent"
	// RunValue is the autostart entry name used on Windows/Linux.
	RunValue = "DocStudioAgent"
)

// Info describes the agent executable and its install state.
type Info struct {
	Name       string `json:"name"`
	Version    string `json:"version"`
	Platform   string `json:"platform"`
	Arch       string `json:"arch"`
	FileName   string `json:"fileName"`
	SizeBytes  int64  `json:"sizeBytes"`
	SHA256     string `json:"sha256"`
	Available  bool   `json:"available"`
	Autostart  bool   `json:"autostart"`
	Executable string `json:"executable,omitempty"`
}

// InstallResult is returned after enabling auto-start for the agent.
type InstallResult struct {
	Installed      bool   `json:"installed"`
	Autostart      bool   `json:"autostart"`
	AutostartPath  string `json:"autostartPath,omitempty"`
	Executable     string `json:"executable,omitempty"`
	DefaultPrinter string `json:"defaultPrinter,omitempty"`
	Message        string `json:"message,omitempty"`
}

// Service inspects and installs the running agent executable. The exported
// fields can be overridden in tests.
type Service struct {
	// ExePath is the agent executable to serve/register for auto-start.
	ExePath string
	// ConfigPath is passed to the agent's --config flag in the autostart entry.
	ConfigPath string
	// GOOS overrides runtime.GOOS in tests.
	GOOS string
	// BaseDir overrides the per-user config base (%AppData% on Windows,
	// ~/.config on Linux) in tests.
	BaseDir string
	// DownloadName overrides the suggested download file name in tests.
	DownloadName string
}

// New returns a Service for the currently running executable and config.
func New(configPath string) *Service {
	exe, _ := os.Executable()
	if resolved, err := filepath.EvalSymlinks(exe); err == nil && resolved != "" {
		exe = resolved
	}
	return &Service{ExePath: exe, ConfigPath: configPath}
}

func (s *Service) goos() string {
	if s.GOOS != "" {
		return s.GOOS
	}
	return runtime.GOOS
}

// FileName returns the installer/executable file name for this platform.
func (s *Service) FileName() string {
	if s.DownloadName != "" {
		return s.DownloadName
	}
	if s.goos() == "windows" {
		return "docstudio-agent.exe"
	}
	return "docstudio-agent"
}

// baseDir returns the per-user base directory for autostart files.
func (s *Service) baseDir() (string, error) {
	if s.BaseDir != "" {
		return s.BaseDir, nil
	}
	if s.goos() == "windows" {
		if appData := strings.TrimSpace(os.Getenv("APPDATA")); appData != "" {
			return appData, nil
		}
	}
	dir, err := os.UserConfigDir()
	if err != nil {
		return "", fmt.Errorf("resolve config directory: %w", err)
	}
	return dir, nil
}

// AutostartPath returns the path of the file that starts the agent at login.
func (s *Service) AutostartPath() string {
	base, err := s.baseDir()
	if err != nil || base == "" {
		return ""
	}
	if s.goos() == "windows" {
		return filepath.Join(base, "Microsoft", "Windows", "Start Menu", "Programs", "Startup", RunValue+".cmd")
	}
	return filepath.Join(base, "autostart", "docstudio-agent.desktop")
}

func (s *Service) autostartEnabled() bool {
	path := s.AutostartPath()
	if path == "" {
		return false
	}
	stat, err := os.Stat(path)
	return err == nil && !stat.IsDir()
}

// Info computes metadata for the agent executable.
func (s *Service) Info() Info {
	info := Info{
		Name:       Name,
		Version:    version.Version,
		Platform:   s.goos(),
		Arch:       runtime.GOARCH,
		FileName:   s.FileName(),
		Autostart:  s.autostartEnabled(),
		Executable: s.ExePath,
	}
	if s.ExePath == "" {
		return info
	}
	stat, err := os.Stat(s.ExePath)
	if err != nil || stat.IsDir() || stat.Size() == 0 {
		return info
	}
	info.SizeBytes = stat.Size()
	info.Available = true
	if sum, err := fileSHA256(s.ExePath); err == nil {
		info.SHA256 = sum
	}
	return info
}

// Open opens the agent executable for a download stream.
func (s *Service) Open() (*os.File, int64, error) {
	if s.ExePath == "" {
		return nil, 0, errors.New("agent executable path is unknown")
	}
	f, err := os.Open(s.ExePath)
	if err != nil {
		return nil, 0, fmt.Errorf("open agent executable: %w", err)
	}
	stat, err := f.Stat()
	if err != nil {
		_ = f.Close()
		return nil, 0, fmt.Errorf("stat agent executable: %w", err)
	}
	if stat.IsDir() || stat.Size() == 0 {
		_ = f.Close()
		return nil, 0, errors.New("agent executable is not available")
	}
	return f, stat.Size(), nil
}

// Install registers the agent to start automatically at login. It is
// idempotent: running it again refreshes the autostart entry.
func (s *Service) Install(defaultPrinter string) (InstallResult, error) {
	result := InstallResult{
		Executable:     s.ExePath,
		DefaultPrinter: strings.TrimSpace(defaultPrinter),
	}
	if strings.TrimSpace(s.ExePath) == "" {
		return result, errors.New("agent executable path is unknown")
	}
	path := s.AutostartPath()
	if path == "" {
		return result, errors.New("could not resolve the startup folder")
	}
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return result, fmt.Errorf("create startup folder: %w", err)
	}
	content := s.autostartContent()
	mode := os.FileMode(0o600)
	if s.goos() != "windows" {
		mode = 0o700
	}
	tmp := path + ".tmp"
	if err := os.WriteFile(tmp, []byte(content), mode); err != nil {
		return result, fmt.Errorf("write startup entry: %w", err)
	}
	if err := os.Rename(tmp, path); err != nil {
		_ = os.Remove(tmp)
		return result, fmt.Errorf("save startup entry: %w", err)
	}
	result.Installed = true
	result.Autostart = true
	result.AutostartPath = path
	result.Message = "DocStudio PC Agent will start automatically when this PC logs in."
	return result, nil
}

func (s *Service) autostartContent() string {
	exe := strings.TrimSpace(s.ExePath)
	args := ""
	if cfg := strings.TrimSpace(s.ConfigPath); cfg != "" {
		args = ` --config "` + cfg + `"`
	}
	if s.goos() == "windows" {
		return "@echo off\r\nstart \"\" \"" + exe + "\"" + args + "\r\n"
	}
	execLine := `"` + strings.ReplaceAll(exe, `"`, `\"`) + `"`
	if cfg := strings.TrimSpace(s.ConfigPath); cfg != "" {
		execLine += ` --config "` + strings.ReplaceAll(cfg, `"`, `\"`) + `"`
	}
	return "[Desktop Entry]\nType=Application\nName=" + Name + "\nComment=DocStudio print agent\nExec=" + execLine +
		"\nTerminal=false\nX-GNOME-Autostart-enabled=true\n"
}

func fileSHA256(path string) (string, error) {
	f, err := os.Open(path)
	if err != nil {
		return "", err
	}
	defer f.Close()
	sum := sha256.New()
	if _, err := io.Copy(sum, f); err != nil {
		return "", err
	}
	return hex.EncodeToString(sum.Sum(nil)), nil
}
