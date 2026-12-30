package software

import (
	"crypto/sha256"
	"encoding/hex"
	"io"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func writeTestExecutable(t *testing.T, dir, name, content string) string {
	t.Helper()
	path := filepath.Join(dir, name)
	if err := os.WriteFile(path, []byte(content), 0o700); err != nil {
		t.Fatalf("write executable: %v", err)
	}
	return path
}

func TestInfoAndOpenExposeExecutable(t *testing.T) {
	dir := t.TempDir()
	content := "MZ fake docstudio agent binary"
	exe := writeTestExecutable(t, dir, "docstudio-agent.exe", content)
	svc := &Service{
		ExePath:    exe,
		ConfigPath: filepath.Join(dir, "config.json"),
		BaseDir:    dir,
		GOOS:       "windows",
	}

	info := svc.Info()
	wantHash := sha256.Sum256([]byte(content))
	if info.Name != Name || info.Platform != "windows" || info.FileName != "docstudio-agent.exe" {
		t.Fatalf("info meta = %+v", info)
	}
	if !info.Available || info.SizeBytes != int64(len(content)) || info.SHA256 != hex.EncodeToString(wantHash[:]) {
		t.Fatalf("info file fields = %+v", info)
	}
	if info.Autostart {
		t.Fatalf("autostart should be false before install: %+v", info)
	}
	if info.Version == "" {
		t.Fatalf("version should be populated: %+v", info)
	}

	f, size, err := svc.Open()
	if err != nil {
		t.Fatalf("Open: %v", err)
	}
	data, err := io.ReadAll(f)
	_ = f.Close()
	if err != nil {
		t.Fatalf("read opened executable: %v", err)
	}
	if size != int64(len(content)) || string(data) != content {
		t.Fatalf("Open = size %d data %q", size, data)
	}

	missing := &Service{ExePath: filepath.Join(dir, "missing.exe"), BaseDir: dir, GOOS: "windows"}
	if got := missing.Info(); got.Available || got.SizeBytes != 0 || got.SHA256 != "" {
		t.Fatalf("missing exe info = %+v", got)
	}
	if _, _, err := missing.Open(); err == nil {
		t.Fatal("Open on missing exe should fail")
	}
	if got := (&Service{BaseDir: dir, GOOS: "windows"}).Info(); got.Available {
		t.Fatalf("empty exe info = %+v", got)
	}
}

func TestInstallWindowsWritesStartupScript(t *testing.T) {
	dir := t.TempDir()
	exe := writeTestExecutable(t, dir, "docstudio-agent.exe", "MZ agent")
	cfg := filepath.Join(dir, "config.json")
	svc := &Service{ExePath: exe, ConfigPath: cfg, BaseDir: dir, GOOS: "windows"}

	result, err := svc.Install("HP LaserJet")
	if err != nil {
		t.Fatalf("Install: %v", err)
	}
	wantPath := filepath.Join(dir, "Microsoft", "Windows", "Start Menu", "Programs", "Startup", "DocStudioAgent.cmd")
	if !result.Installed || !result.Autostart || result.AutostartPath != wantPath {
		t.Fatalf("result = %+v", result)
	}
	if result.DefaultPrinter != "HP LaserJet" || result.Executable != exe || result.Message == "" {
		t.Fatalf("result details = %+v", result)
	}
	raw, err := os.ReadFile(wantPath)
	if err != nil {
		t.Fatalf("read startup script: %v", err)
	}
	script := string(raw)
	if !strings.HasPrefix(script, "@echo off\r\nstart \"\" \""+exe+"\"") {
		t.Fatalf("startup script = %q", script)
	}
	if !strings.Contains(script, `--config "`+cfg+`"`) {
		t.Fatalf("startup script missing config: %q", script)
	}
	if !svc.Info().Autostart {
		t.Fatal("Info should report autostart after Install")
	}
	if _, err := os.Stat(wantPath + ".tmp"); !os.IsNotExist(err) {
		t.Fatalf("temp startup file left behind: %v", err)
	}

	// Running install again refreshes the entry without failing.
	if _, err := svc.Install(""); err != nil {
		t.Fatalf("second Install: %v", err)
	}
}

func TestInstallLinuxWritesDesktopEntry(t *testing.T) {
	dir := t.TempDir()
	exe := writeTestExecutable(t, dir, "docstudio-agent", "ELF fake")
	svc := &Service{ExePath: exe, ConfigPath: "/etc/docstudio/config.json", BaseDir: dir, GOOS: "linux"}
	if got := svc.FileName(); got != "docstudio-agent" {
		t.Fatalf("FileName = %q", got)
	}
	result, err := svc.Install("")
	if err != nil {
		t.Fatalf("Install: %v", err)
	}
	wantPath := filepath.Join(dir, "autostart", "docstudio-agent.desktop")
	if result.AutostartPath != wantPath || !result.Installed {
		t.Fatalf("result = %+v", result)
	}
	raw, err := os.ReadFile(wantPath)
	if err != nil {
		t.Fatalf("read desktop entry: %v", err)
	}
	entry := string(raw)
	if !strings.Contains(entry, "[Desktop Entry]") || !strings.Contains(entry, "Type=Application") {
		t.Fatalf("desktop entry = %q", entry)
	}
	if !strings.Contains(entry, `Exec="`+exe+`" --config "/etc/docstudio/config.json"`) {
		t.Fatalf("desktop Exec line = %q", entry)
	}

	// DownloadName overrides the suggested file name.
	svc.DownloadName = "custom-name.bin"
	if got := svc.FileName(); got != "custom-name.bin" {
		t.Fatalf("overridden FileName = %q", got)
	}
}

func TestInstallRequiresExecutablePath(t *testing.T) {
	svc := &Service{BaseDir: t.TempDir(), GOOS: "windows"}
	if _, err := svc.Install(""); err == nil {
		t.Fatal("Install without ExePath should fail")
	}
}
