package server

import (
	"net/http"
	"strings"
	"testing"
)

func TestPairingCodeAndQrRequireToken(t *testing.T) {
	_, ts := newTestServer(t)

	resp, _ := doRequest(t, http.MethodGet, ts.URL+"/api/v1/pairing-code", "", "", nil)
	if resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("GET /api/v1/pairing-code without token = %d, want 401", resp.StatusCode)
	}
	resp, _ = doRequest(t, http.MethodGet, ts.URL+"/api/v1/pair-qr.png", "", "", nil)
	if resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("GET /api/v1/pair-qr.png without token = %d, want 401", resp.StatusCode)
	}

	resp, body := doRequest(t, http.MethodGet, ts.URL+"/api/v1/pairing-code", testToken, "", nil)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("GET /api/v1/pairing-code = %d, body=%s", resp.StatusCode, body)
	}
	text := string(body)
	for _, want := range []string{"docstudio-agent://pair", "token=TESTTOKEN", "host=", "editorUrl"} {
		if !strings.Contains(text, want) {
			t.Fatalf("pairing-code response missing %q: %s", want, text)
		}
	}

	resp, body = doRequest(t, http.MethodGet, ts.URL+"/api/v1/pair-qr.png", testToken, "", nil)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("GET /api/v1/pair-qr.png = %d", resp.StatusCode)
	}
	if ct := resp.Header.Get("Content-Type"); ct != "image/png" {
		t.Fatalf("pair-qr Content-Type = %q, want image/png", ct)
	}
	if len(body) < 8 || string(body[:4]) != "\x89PNG" {
		t.Fatalf("pair-qr body is not a PNG (%d bytes)", len(body))
	}
}
