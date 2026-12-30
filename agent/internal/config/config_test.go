package config

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestLoadCreatesConfigWithToken(t *testing.T) {
	path := filepath.Join(t.TempDir(), "agent", "config.json")
	cfg, err := Load(path)
	if err != nil {
		t.Fatalf("Load: %v", err)
	}
	if len(cfg.Token) != tokenLength {
		t.Fatalf("token length = %d, want %d", len(cfg.Token), tokenLength)
	}
	for _, r := range cfg.Token {
		if !strings.ContainsRune(tokenAlphabet, r) {
			t.Fatalf("token contains %q, not in alphabet", r)
		}
	}
	if cfg.Port != DefaultPort || cfg.DiscoveryPort != DefaultDiscoveryPort {
		t.Fatalf("unexpected ports: %d/%d", cfg.Port, cfg.DiscoveryPort)
	}
	if cfg.Name == "" {
		t.Fatal("name must default to the hostname")
	}
	if len(cfg.InboxDirs) != 1 || !strings.HasSuffix(filepath.ToSlash(cfg.InboxDirs[0]), "/inbox") {
		t.Fatalf("inbox = %v", cfg.InboxDirs)
	}
	if _, err := os.Stat(path); err != nil {
		t.Fatalf("config file was not saved: %v", err)
	}
	again, err := Load(path)
	if err != nil {
		t.Fatalf("reload: %v", err)
	}
	if again.Token != cfg.Token {
		t.Fatalf("token changed across reload: %q != %q", again.Token, cfg.Token)
	}
}

func TestLoadNormalizesMissingFields(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "config.json")
	content := `{"name":"Shop PC","port":99999,"token":""}`
	if err := os.WriteFile(path, []byte(content), 0o600); err != nil {
		t.Fatal(err)
	}
	cfg, err := Load(path)
	if err != nil {
		t.Fatalf("Load: %v", err)
	}
	if cfg.Name != "Shop PC" {
		t.Fatalf("name = %q", cfg.Name)
	}
	if cfg.Port != DefaultPort || cfg.DiscoveryPort != DefaultDiscoveryPort {
		t.Fatalf("ports not normalized: %d/%d", cfg.Port, cfg.DiscoveryPort)
	}
	if len(cfg.Token) != tokenLength {
		t.Fatalf("token not generated: %q", cfg.Token)
	}
	if len(cfg.InboxDirs) != 1 {
		t.Fatalf("inbox not defaulted: %v", cfg.InboxDirs)
	}
	// Normalized values must have been persisted.
	reloaded, err := Load(path)
	if err != nil {
		t.Fatal(err)
	}
	if reloaded.Token != cfg.Token || reloaded.Port != cfg.Port || len(reloaded.InboxDirs) != 1 {
		t.Fatalf("normalized config was not saved: %+v", reloaded)
	}
}

func TestLoadRejectsInvalidJSON(t *testing.T) {
	path := filepath.Join(t.TempDir(), "config.json")
	if err := os.WriteFile(path, []byte("{not json"), 0o600); err != nil {
		t.Fatal(err)
	}
	if _, err := Load(path); err == nil {
		t.Fatal("expected an error for invalid JSON")
	}
}

func TestSaveRoundTrip(t *testing.T) {
	path := filepath.Join(t.TempDir(), "nested", "config.json")
	want := Config{
		Name:          "CSC Centre",
		Token:         "ABCD2345",
		Port:          50000,
		DiscoveryPort: 50001,
		InboxDirs:     []string{`C:\Inbox`, `D:\Print\Inbox`},
		SumatraPath:   `C:\Tools\SumatraPDF.exe`,
		Ghostscript:   `C:\gs\gswin64c.exe`,
	}
	if err := Save(path, want); err != nil {
		t.Fatalf("Save: %v", err)
	}
	got, err := Load(path)
	if err != nil {
		t.Fatalf("Load: %v", err)
	}
	if got.Name != want.Name || got.Token != want.Token || got.Port != want.Port || got.DiscoveryPort != want.DiscoveryPort {
		t.Fatalf("round trip mismatch: %+v vs %+v", got, want)
	}
	if len(got.InboxDirs) != 2 || got.InboxDirs[1] != want.InboxDirs[1] {
		t.Fatalf("inbox mismatch: %v", got.InboxDirs)
	}
	if got.SumatraPath != want.SumatraPath || got.Ghostscript != want.Ghostscript {
		t.Fatalf("tool paths mismatch: %+v", got)
	}
}

func TestRelaySettingsRoundTripAndConfigured(t *testing.T) {
	path := filepath.Join(t.TempDir(), "config.json")
	want := Config{
		Name:          "Shop PC",
		Token:         "ABCD2345",
		Port:          DefaultPort,
		DiscoveryPort: DefaultDiscoveryPort,
		RelayURL:      "https://relay.example.com",
		RelayShopID:   "0123456789abcdef",
		RelayToken:    "relay-agent-token-48-hex-characters-0000000000",
	}
	if err := Save(path, want); err != nil {
		t.Fatalf("Save: %v", err)
	}
	got, err := Load(path)
	if err != nil {
		t.Fatalf("Load: %v", err)
	}
	if got.RelayURL != want.RelayURL || got.RelayShopID != want.RelayShopID || got.RelayToken != want.RelayToken {
		t.Fatalf("relay settings mismatch: %+v vs %+v", got, want)
	}
	if !got.RelayConfigured() {
		t.Fatal("RelayConfigured = false for a relay-configured file")
	}

	plain, err := Load(filepath.Join(t.TempDir(), "fresh.json"))
	if err != nil {
		t.Fatalf("Load fresh: %v", err)
	}
	if plain.RelayConfigured() {
		t.Fatalf("fresh config unexpectedly has relay settings: %+v", plain)
	}

	// Any single relay value counts as configured so partial settings are rejected by the caller.
	partial := Config{RelayToken: "only-a-token"}
	if !partial.RelayConfigured() {
		t.Fatal("RelayConfigured = false for a partial configuration")
	}
}

func TestNewTokenIsRandomAndInAlphabet(t *testing.T) {
	seen := map[string]bool{}
	for i := 0; i < 200; i++ {
		token := NewToken()
		if len(token) != tokenLength {
			t.Fatalf("token length = %d", len(token))
		}
		for _, r := range token {
			if !strings.ContainsRune(tokenAlphabet, r) {
				t.Fatalf("token %q contains invalid rune %q", token, r)
			}
		}
		seen[token] = true
	}
	if len(seen) < 195 {
		t.Fatalf("tokens are not random enough: %d distinct out of 200", len(seen))
	}
}
