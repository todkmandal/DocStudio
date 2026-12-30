// Package config loads and persists the PC agent settings (name, pairing
// token, ports and inbox directories) in a small JSON file.
package config

import (
	"crypto/rand"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
)

const (
	// DefaultPort is the TCP port of the HTTP API.
	DefaultPort = 47820
	// DefaultDiscoveryPort is the UDP port used for LAN discovery.
	DefaultDiscoveryPort = 47821

	tokenAlphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
	tokenLength   = 8
)

// Config holds the persisted agent settings. Command line flags may override
// these at runtime; overrides are written back to the config file.
type Config struct {
	Name          string   `json:"name"`
	Token         string   `json:"token"`
	Port          int      `json:"port"`
	DiscoveryPort int      `json:"discoveryPort"`
	InboxDirs     []string `json:"inboxDirs"`
	SumatraPath   string   `json:"sumatraPath,omitempty"`
	Ghostscript   string   `json:"ghostscriptPath,omitempty"`

	// Optional cloud relay pairing (Phase 4). When all three values are set the
	// agent polls the relay for jobs uploaded through the PWA QR intake page.
	RelayURL    string `json:"relayUrl,omitempty"`
	RelayShopID string `json:"relayShopId,omitempty"`
	RelayToken  string `json:"relayToken,omitempty"`

	// DefaultPrinter is the shop's preferred printer (USB/wired or Wi-Fi) for
	// jobs that do not name one (LAN, QR relay and USB inbox jobs).
	DefaultPrinter string `json:"defaultPrinter,omitempty"`
}

// RelayConfigured reports whether any relay setting is present. Valid
// configurations set all three relay values or none of them.
func (c Config) RelayConfigured() bool {
	return strings.TrimSpace(c.RelayURL) != "" || strings.TrimSpace(c.RelayShopID) != "" || strings.TrimSpace(c.RelayToken) != ""
}

// DefaultDir returns the per-user directory that holds the config file.
func DefaultDir() (string, error) {
	base, err := os.UserConfigDir()
	if err != nil || strings.TrimSpace(base) == "" {
		home, herr := os.UserHomeDir()
		if herr != nil {
			return "", fmt.Errorf("resolve config directory: %w", herr)
		}
		base = filepath.Join(home, ".config")
	}
	return filepath.Join(base, "docstudio-agent"), nil
}

// NewToken returns a fresh random pairing token.
func NewToken() string {
	return randToken(rand.Reader)
}

func randToken(r io.Reader) string {
	out := make([]byte, 0, tokenLength)
	buf := make([]byte, tokenLength)
	limit := 256 - (256 % len(tokenAlphabet))
	for len(out) < tokenLength {
		n := tokenLength - len(out)
		if _, err := io.ReadFull(r, buf[:n]); err != nil {
			continue
		}
		for _, b := range buf[:n] {
			v := int(b)
			if v >= limit {
				continue
			}
			out = append(out, tokenAlphabet[v%len(tokenAlphabet)])
			if len(out) == tokenLength {
				break
			}
		}
	}
	return string(out)
}

// Load reads the config file at path. A missing file is created with a fresh
// pairing token and a default inbox next to the file.
func Load(path string) (Config, error) {
	hostname, _ := os.Hostname()
	cfg := Config{
		Name:          hostname,
		Port:          DefaultPort,
		DiscoveryPort: DefaultDiscoveryPort,
	}
	data, err := os.ReadFile(path)
	switch {
	case err == nil:
		if err := json.Unmarshal(data, &cfg); err != nil {
			return Config{}, fmt.Errorf("parse %s: %w", path, err)
		}
		if cfg.normalize(filepath.Dir(path)) {
			if err := Save(path, cfg); err != nil {
				return Config{}, err
			}
		}
		return cfg, nil
	case errors.Is(err, os.ErrNotExist):
		cfg.Token = NewToken()
		cfg.InboxDirs = []string{filepath.Join(filepath.Dir(path), "inbox")}
		if err := Save(path, cfg); err != nil {
			return Config{}, err
		}
		return cfg, nil
	default:
		return Config{}, fmt.Errorf("read %s: %w", path, err)
	}
}

// normalize fills in missing values and reports whether anything changed.
func (c *Config) normalize(baseDir string) bool {
	changed := false
	if strings.TrimSpace(c.Name) == "" {
		hostname, _ := os.Hostname()
		if hostname == "" {
			hostname = "DocStudio PC"
		}
		c.Name = hostname
		changed = true
	}
	if strings.TrimSpace(c.Token) == "" {
		c.Token = NewToken()
		changed = true
	}
	if c.Port < 1 || c.Port > 65535 {
		c.Port = DefaultPort
		changed = true
	}
	if c.DiscoveryPort < 1 || c.DiscoveryPort > 65535 {
		c.DiscoveryPort = DefaultDiscoveryPort
		changed = true
	}
	if len(c.InboxDirs) == 0 {
		c.InboxDirs = []string{filepath.Join(baseDir, "inbox")}
		changed = true
	}
	return changed
}

// Save writes cfg to path atomically with restrictive permissions because the
// file contains the pairing token.
func Save(path string, cfg Config) error {
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return fmt.Errorf("create config directory: %w", err)
	}
	data, err := json.MarshalIndent(cfg, "", "  ")
	if err != nil {
		return fmt.Errorf("encode config: %w", err)
	}
	tmp := path + ".tmp"
	if err := os.WriteFile(tmp, append(data, '\n'), 0o600); err != nil {
		return fmt.Errorf("write config: %w", err)
	}
	if err := os.Rename(tmp, path); err != nil {
		_ = os.Remove(tmp)
		return fmt.Errorf("save config: %w", err)
	}
	return nil
}
