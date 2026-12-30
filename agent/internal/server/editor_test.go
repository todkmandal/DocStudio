package server

import (
	"net/http"
	"strings"
	"testing"
)

// The PC editor page is static (no data), so it loads without a token; every
// API behind it (printers, jobs, inbox) must still require the pairing token.
func TestEditorPagesServeWithoutToken(t *testing.T) {
	_, ts := newTestServer(t)

	noFollow := &http.Client{CheckRedirect: func(_ *http.Request, _ []*http.Request) error { return http.ErrUseLastResponse }}
	rresp, rerr := noFollow.Get(ts.URL + "/editor")
	if rerr != nil {
		t.Fatalf("GET /editor: %v", rerr)
	}
	defer rresp.Body.Close()
	if rresp.StatusCode != http.StatusFound {
		t.Fatalf("GET /editor = %d, want 302 redirect: %s", rresp.StatusCode, rresp.Header.Get("Location"))
	}
	if loc := rresp.Header.Get("Location"); loc != "/editor/" {
		t.Fatalf("GET /editor Location = %q, want /editor/", loc)
	}

	resp, body := doRequest(t, http.MethodGet, ts.URL+"/editor/", "", "", nil)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("GET /editor/ = %d", resp.StatusCode)
	}
	html := string(body)
	for _, want := range []string{"DocStudio PC Editor", "pageCanvas", "app.js", "styles.css"} {
		if !strings.Contains(html, want) {
			t.Fatalf("editor page missing %q", want)
		}
	}
	if len(body) == 0 {
		t.Fatal("editor page is empty")
	}

	resp, body = doRequest(t, http.MethodGet, ts.URL+"/editor/app.js", "", "", nil)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("GET /editor/app.js = %d", resp.StatusCode)
	}
	js := string(body)
	for _, want := range []string{"makePdfBlob", "passport", "aadhaar", "/api/v1/jobs"} {
		if !strings.Contains(js, want) {
			t.Fatalf("editor app.js missing %q", want)
		}
	}

	resp, _ = doRequest(t, http.MethodGet, ts.URL+"/editor/styles.css", "", "", nil)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("GET /editor/styles.css = %d", resp.StatusCode)
	}
}

func TestEditorDoesNotWeakenApiAuth(t *testing.T) {
	_, ts := newTestServer(t)
	for _, path := range []string{"/api/v1/printers", "/api/v1/jobs", "/api/v1/inbox"} {
		resp, _ := doRequest(t, http.MethodGet, ts.URL+path, "", "", nil)
		if resp.StatusCode != http.StatusUnauthorized {
			t.Fatalf("GET %s without token = %d, want 401", path, resp.StatusCode)
		}
	}
}
