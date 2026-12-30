package server

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	"mime/multipart"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"docstudio.local/agent/internal/convert"
	"docstudio.local/agent/internal/jobs"
	"docstudio.local/agent/internal/printer"
	"docstudio.local/agent/internal/relay"
	"docstudio.local/agent/internal/software"
)

const testToken = "TESTTOKEN"

type envelope struct {
	Job   *jobs.Job  `json:"job"`
	Jobs  []jobs.Job `json:"jobs"`
	Error string     `json:"error"`
}

var pdfBytes = []byte("%PDF-1.4\n1 0 obj\n<< /Type /Catalog >>\nendobj\n%%EOF\n")

func newTestServer(t *testing.T) (*jobs.Manager, *httptest.Server) {
	t.Helper()
	store, err := jobs.NewStore(filepath.Join(t.TempDir(), "jobs"))
	if err != nil {
		t.Fatalf("NewStore: %v", err)
	}
	manager := jobs.NewManager(store, printer.NewDryRun(), nil)
	srv := New(Options{
		Token:    testToken,
		Name:     "Test PC",
		Platform: "windows",
		Version:  "9.9.9",
		Manager:  manager,
		PrinterList: func(ctx context.Context) ([]printer.Info, error) {
			return []printer.Info{
				{Name: "HP LaserJet", IsDefault: true, Status: "idle"},
				{Name: "PDF", Status: "idle"},
			}, nil
		},
	})
	ts := httptest.NewServer(srv.Handler())
	t.Cleanup(ts.Close)
	return manager, ts
}

func doRequest(t *testing.T, method, url, token, contentType string, body []byte) (*http.Response, []byte) {
	t.Helper()
	var reader io.Reader
	if body != nil {
		reader = bytes.NewReader(body)
	}
	req, err := http.NewRequest(method, url, reader)
	if err != nil {
		t.Fatalf("NewRequest: %v", err)
	}
	if token != "" {
		req.Header.Set("X-DocStudio-Token", token)
	}
	if contentType != "" {
		req.Header.Set("Content-Type", contentType)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatalf("%s %s: %v", method, url, err)
	}
	defer resp.Body.Close()
	data, err := io.ReadAll(resp.Body)
	if err != nil {
		t.Fatalf("read body: %v", err)
	}
	return resp, data
}

func decode(t *testing.T, data []byte) envelope {
	t.Helper()
	var env envelope
	if err := json.Unmarshal(data, &env); err != nil {
		t.Fatalf("decode %s: %v", data, err)
	}
	return env
}

func TestHealthAndPingNeedNoToken(t *testing.T) {
	_, ts := newTestServer(t)
	resp, body := doRequest(t, http.MethodGet, ts.URL+"/healthz", "", "", nil)
	if resp.StatusCode != http.StatusOK || strings.TrimSpace(string(body)) != "ok" {
		t.Fatalf("healthz = %d %q", resp.StatusCode, body)
	}
	resp, body = doRequest(t, http.MethodGet, ts.URL+"/api/v1/ping", "", "", nil)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("ping = %d %s", resp.StatusCode, body)
	}
	var ping struct {
		Service      string `json:"service"`
		Version      string `json:"version"`
		Protocol     int    `json:"protocol"`
		Name         string `json:"name"`
		Platform     string `json:"platform"`
		AuthRequired bool   `json:"authRequired"`
	}
	if err := json.Unmarshal(body, &ping); err != nil {
		t.Fatal(err)
	}
	if ping.Service != "docstudio-agent" || ping.Version != "9.9.9" || ping.Protocol != 1 || ping.Name != "Test PC" || ping.Platform != "windows" || !ping.AuthRequired {
		t.Fatalf("ping = %+v", ping)
	}
}

func TestTokenRequiredForProtectedRoutes(t *testing.T) {
	_, ts := newTestServer(t)
	for _, tc := range []struct {
		method string
		path   string
		body   []byte
	}{
		{http.MethodGet, "/api/v1/printers", nil},
		{http.MethodPut, "/api/v1/printers/default", []byte(`{"name":"PDF"}`)},
		{http.MethodPost, "/api/v1/jobs", pdfBytes},
		{http.MethodGet, "/api/v1/jobs", nil},
		{http.MethodGet, "/api/v1/jobs/abc", nil},
		{http.MethodDelete, "/api/v1/jobs/abc", nil},
		{http.MethodGet, "/api/v1/inbox", nil},
		{http.MethodGet, "/api/v1/inbox/abc/file", nil},
		{http.MethodDelete, "/api/v1/inbox/abc", nil},
		{http.MethodGet, "/api/v1/software", nil},
		{http.MethodGet, "/api/v1/software/download", nil},
		{http.MethodPost, "/api/v1/software/install", nil},
	} {
		resp, body := doRequest(t, tc.method, ts.URL+tc.path, "", "application/pdf", tc.body)
		if resp.StatusCode != http.StatusUnauthorized {
			t.Fatalf("%s %s without token = %d %s", tc.method, tc.path, resp.StatusCode, body)
		}
		resp, _ = doRequest(t, tc.method, ts.URL+tc.path, "WRONG", "application/pdf", tc.body)
		if resp.StatusCode != http.StatusUnauthorized {
			t.Fatalf("%s %s with wrong token = %d", tc.method, tc.path, resp.StatusCode)
		}
	}
}

func TestPrintersEndpoint(t *testing.T) {
	_, ts := newTestServer(t)
	resp, body := doRequest(t, http.MethodGet, ts.URL+"/api/v1/printers", testToken, "", nil)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("printers = %d %s", resp.StatusCode, body)
	}
	var got struct {
		Printers []printer.Info `json:"printers"`
		Default  string         `json:"default"`
	}
	if err := json.Unmarshal(body, &got); err != nil {
		t.Fatal(err)
	}
	if len(got.Printers) != 2 || got.Default != "HP LaserJet" || !got.Printers[0].IsDefault {
		t.Fatalf("printers = %+v", got)
	}

	// Bearer tokens are accepted as well.
	req, _ := http.NewRequest(http.MethodGet, ts.URL+"/api/v1/printers", nil)
	req.Header.Set("Authorization", "Bearer "+testToken)
	res, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK {
		t.Fatalf("bearer auth = %d", res.StatusCode)
	}
}

func TestPrintersEndpointReportsErrors(t *testing.T) {
	store, _ := jobs.NewStore(filepath.Join(t.TempDir(), "jobs"))
	srv := New(Options{
		Token:   testToken,
		Manager: jobs.NewManager(store, printer.NewDryRun(), nil),
		PrinterList: func(ctx context.Context) ([]printer.Info, error) {
			return nil, errors.New("cups is not running")
		},
	})
	ts := httptest.NewServer(srv.Handler())
	defer ts.Close()
	resp, body := doRequest(t, http.MethodGet, ts.URL+"/api/v1/printers", testToken, "", nil)
	if resp.StatusCode != http.StatusInternalServerError || !strings.Contains(string(body), "cups is not running") {
		t.Fatalf("printers error = %d %s", resp.StatusCode, body)
	}
}

func TestCreateJobRawPDF(t *testing.T) {
	manager, ts := newTestServer(t)
	url := ts.URL + "/api/v1/jobs?title=Passport%20sheet&printer=HP%20LaserJet&copies=2&duplex=true&color=false&paper=A4&filename=sheet.pdf"
	resp, body := doRequest(t, http.MethodPost, url, testToken, "application/pdf", pdfBytes)
	if resp.StatusCode != http.StatusCreated {
		t.Fatalf("create = %d %s", resp.StatusCode, body)
	}
	env := decode(t, body)
	if env.Job == nil {
		t.Fatalf("missing job in %s", body)
	}
	job := *env.Job
	if job.Title != "Passport sheet" || job.Printer != "HP LaserJet" || job.Copies != 2 || !job.Duplex || job.Color || job.Paper != "A4" {
		t.Fatalf("job = %+v", job)
	}
	if job.Status != jobs.StatusQueued || job.Source != "api" || job.FileName != "sheet.pdf" || job.Bytes != int64(len(pdfBytes)) {
		t.Fatalf("job state = %+v", job)
	}

	resp, body = doRequest(t, http.MethodGet, ts.URL+"/api/v1/jobs/"+job.ID, testToken, "", nil)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("get = %d %s", resp.StatusCode, body)
	}
	if got := decode(t, body).Job; got == nil || got.ID != job.ID {
		t.Fatalf("get job = %s", body)
	}

	resp, body = doRequest(t, http.MethodGet, ts.URL+"/api/v1/jobs", testToken, "", nil)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("list = %d %s", resp.StatusCode, body)
	}
	list := decode(t, body).Jobs
	if len(list) != 1 || list[0].ID != job.ID {
		t.Fatalf("list = %+v", list)
	}

	path, ok := manager.Store().FilePath(job.ID)
	if !ok {
		t.Fatal("job file missing")
	}
	if info, err := os.ReadFile(path); err != nil || !bytes.Equal(info, pdfBytes) {
		t.Fatalf("stored file = %q, %v", info, err)
	}
}

func TestCreateJobDefaults(t *testing.T) {
	_, ts := newTestServer(t)
	resp, body := doRequest(t, http.MethodPost, ts.URL+"/api/v1/jobs", testToken, "application/pdf", pdfBytes)
	if resp.StatusCode != http.StatusCreated {
		t.Fatalf("create = %d %s", resp.StatusCode, body)
	}
	job := decode(t, body).Job
	if job.Copies != 1 || !job.Color || job.Duplex || job.Printer != "" || job.Paper != "" || job.Title != "DocStudio print job" || job.FileName != "document.pdf" {
		t.Fatalf("defaults = %+v", job)
	}
	// copies=0 is normalized to 1.
	resp, body = doRequest(t, http.MethodPost, ts.URL+"/api/v1/jobs?copies=0", testToken, "application/pdf", pdfBytes)
	if resp.StatusCode != http.StatusCreated || decode(t, body).Job.Copies != 1 {
		t.Fatalf("copies=0 = %d %s", resp.StatusCode, body)
	}
}

func TestCreateJobMultipart(t *testing.T) {
	_, ts := newTestServer(t)
	var buf bytes.Buffer
	writer := multipart.NewWriter(&buf)
	for key, value := range map[string]string{
		"title":   "Multipart doc",
		"printer": "PDF",
		"copies":  "3",
		"duplex":  "true",
		"color":   "true",
		"paper":   "Letter",
	} {
		if err := writer.WriteField(key, value); err != nil {
			t.Fatal(err)
		}
	}
	part, err := writer.CreateFormFile("file", "scan.pdf")
	if err != nil {
		t.Fatal(err)
	}
	if _, err := part.Write(pdfBytes); err != nil {
		t.Fatal(err)
	}
	if err := writer.Close(); err != nil {
		t.Fatal(err)
	}
	resp, body := doRequest(t, http.MethodPost, ts.URL+"/api/v1/jobs", testToken, writer.FormDataContentType(), buf.Bytes())
	if resp.StatusCode != http.StatusCreated {
		t.Fatalf("multipart create = %d %s", resp.StatusCode, body)
	}
	job := decode(t, body).Job
	if job.Title != "Multipart doc" || job.Printer != "PDF" || job.Copies != 3 || !job.Duplex || !job.Color || job.Paper != "Letter" || job.FileName != "scan.pdf" {
		t.Fatalf("multipart job = %+v", job)
	}
}

func TestCreateJobRejectsBadRequests(t *testing.T) {
	_, ts := newTestServer(t)
	cases := []struct {
		name        string
		query       string
		body        []byte
		contentType string
	}{
		{"non-pdf", "", []byte("hello world"), "application/pdf"},
		{"empty", "", nil, "application/pdf"},
		{"bad copies", "copies=abc", pdfBytes, "application/pdf"},
		{"too many copies", "copies=100", pdfBytes, "application/pdf"},
		{"negative copies", "copies=-2", pdfBytes, "application/pdf"},
		{"bad duplex", "duplex=maybe", pdfBytes, "application/pdf"},
		{"bad color", "color=2", pdfBytes, "application/pdf"},
	}
	for _, tc := range cases {
		resp, body := doRequest(t, http.MethodPost, ts.URL+"/api/v1/jobs?"+tc.query, testToken, tc.contentType, tc.body)
		if resp.StatusCode != http.StatusBadRequest {
			t.Fatalf("%s: status = %d body = %s", tc.name, resp.StatusCode, body)
		}
		if env := decode(t, body); env.Error == "" {
			t.Fatalf("%s: missing error message in %s", tc.name, body)
		}
	}

	// Multipart without a file field.
	var buf bytes.Buffer
	writer := multipart.NewWriter(&buf)
	_ = writer.WriteField("title", "no file")
	_ = writer.Close()
	resp, body := doRequest(t, http.MethodPost, ts.URL+"/api/v1/jobs", testToken, writer.FormDataContentType(), buf.Bytes())
	if resp.StatusCode != http.StatusBadRequest {
		t.Fatalf("multipart without file = %d %s", resp.StatusCode, body)
	}

	// Missing / unknown job.
	resp, _ = doRequest(t, http.MethodGet, ts.URL+"/api/v1/jobs/missing", testToken, "", nil)
	if resp.StatusCode != http.StatusNotFound {
		t.Fatalf("missing job get = %d", resp.StatusCode)
	}
	resp, _ = doRequest(t, http.MethodDelete, ts.URL+"/api/v1/jobs/missing", testToken, "", nil)
	if resp.StatusCode != http.StatusNotFound {
		t.Fatalf("missing job delete = %d", resp.StatusCode)
	}
}

func TestDeleteJobAndConflict(t *testing.T) {
	manager, ts := newTestServer(t)
	resp, body := doRequest(t, http.MethodPost, ts.URL+"/api/v1/jobs", testToken, "application/pdf", pdfBytes)
	if resp.StatusCode != http.StatusCreated {
		t.Fatalf("create = %d %s", resp.StatusCode, body)
	}
	job := decode(t, body).Job

	// A job that is printing cannot be deleted.
	if _, ok, err := manager.Store().Transition(job.ID, jobs.StatusQueued, jobs.StatusPrinting, ""); !ok || err != nil {
		t.Fatalf("transition: %v %v", ok, err)
	}
	resp, body = doRequest(t, http.MethodDelete, ts.URL+"/api/v1/jobs/"+job.ID, testToken, "", nil)
	if resp.StatusCode != http.StatusConflict || !strings.Contains(string(body), "printing") {
		t.Fatalf("delete printing = %d %s", resp.StatusCode, body)
	}

	// Once finished it can be deleted.
	_, _, _ = manager.Store().SetStatus(job.ID, jobs.StatusDone, "")
	resp, body = doRequest(t, http.MethodDelete, ts.URL+"/api/v1/jobs/"+job.ID, testToken, "", nil)
	if resp.StatusCode != http.StatusOK || !strings.Contains(string(body), `"deleted":true`) {
		t.Fatalf("delete = %d %s", resp.StatusCode, body)
	}
	resp, _ = doRequest(t, http.MethodGet, ts.URL+"/api/v1/jobs/"+job.ID, testToken, "", nil)
	if resp.StatusCode != http.StatusNotFound {
		t.Fatalf("get after delete = %d", resp.StatusCode)
	}
}

func TestListJobsStartsEmpty(t *testing.T) {
	_, ts := newTestServer(t)
	resp, body := doRequest(t, http.MethodGet, ts.URL+"/api/v1/jobs", testToken, "", nil)
	if resp.StatusCode != http.StatusOK || strings.TrimSpace(string(body)) != `{"jobs":[]}` {
		t.Fatalf("empty list = %d %q", resp.StatusCode, body)
	}
}

func TestMethodNotAllowed(t *testing.T) {
	_, ts := newTestServer(t)
	resp, _ := doRequest(t, http.MethodPut, ts.URL+"/api/v1/jobs", testToken, "application/pdf", pdfBytes)
	if resp.StatusCode != http.StatusMethodNotAllowed {
		t.Fatalf("PUT jobs = %d", resp.StatusCode)
	}
}

type fakeConverter struct {
	available bool
	res       convert.Result
	err       error
	lastReq   convert.Request
	lastBytes []byte
}

func (f *fakeConverter) Available() bool { return f.available }
func (f *fakeConverter) Convert(ctx context.Context, req convert.Request, r io.Reader) (convert.Result, error) {
	f.lastReq = req
	b, _ := io.ReadAll(r)
	f.lastBytes = b
	if f.err != nil {
		return convert.Result{}, f.err
	}
	return f.res, nil
}

func newConvertTestServer(t *testing.T, c convert.Converter) *httptest.Server {
	t.Helper()
	srv := New(Options{
		Token:     testToken,
		Name:      "Test PC",
		Platform:  "windows",
		Version:   "9.9.9",
		Converter: c,
	})
	ts := httptest.NewServer(srv.Handler())
	t.Cleanup(ts.Close)
	return ts
}

func TestConvertRequiresAuthAndConverter(t *testing.T) {
	ts := newConvertTestServer(t, nil)
	resp, body := doRequest(t, http.MethodPost, ts.URL+"/api/v1/convert?filename=a.docx", testToken, "application/octet-stream", []byte("hello"))
	if resp.StatusCode != http.StatusServiceUnavailable {
		t.Fatalf("status = %d body=%s", resp.StatusCode, body)
	}
	if !strings.Contains(string(body), "converter") {
		t.Fatalf("body = %s", body)
	}

	ts2 := newConvertTestServer(t, &fakeConverter{available: true, res: convert.Result{PDF: []byte("%PDF-1.4\n"), FileName: "a.pdf"}})
	resp, _ = doRequest(t, http.MethodPost, ts2.URL+"/api/v1/convert?filename=a.docx", "", "application/octet-stream", []byte("hello"))
	if resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("unauth status = %d", resp.StatusCode)
	}
}

func TestConvertReturnsPdf(t *testing.T) {
	fc := &fakeConverter{available: true, res: convert.Result{PDF: []byte("%PDF-1.4 converted"), FileName: "report.pdf"}}
	ts := newConvertTestServer(t, fc)
	resp, body := doRequest(t, http.MethodPost, ts.URL+"/api/v1/convert?filename=report.docx", testToken, "application/octet-stream", []byte("doc-bytes"))
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("status = %d body=%s", resp.StatusCode, body)
	}
	if got := resp.Header.Get("Content-Type"); got != "application/pdf" {
		t.Fatalf("content-type = %q", got)
	}
	if !strings.Contains(resp.Header.Get("Content-Disposition"), "report.pdf") {
		t.Fatalf("content-disposition = %q", resp.Header.Get("Content-Disposition"))
	}
	if string(body) != "%PDF-1.4 converted" {
		t.Fatalf("body = %q", string(body))
	}
	if fc.lastReq.FileName != "report.docx" || string(fc.lastBytes) != "doc-bytes" {
		t.Fatalf("req=%+v bytes=%q", fc.lastReq, string(fc.lastBytes))
	}
}

func TestConvertMultipartAndErrors(t *testing.T) {
	fc := &fakeConverter{available: true, res: convert.Result{PDF: []byte("%PDF-1.4 ok"), FileName: "x.pdf"}}
	ts := newConvertTestServer(t, fc)
	var buf bytes.Buffer
	w := multipart.NewWriter(&buf)
	part, _ := w.CreateFormFile("file", "sheet.xlsx")
	_, _ = part.Write([]byte("excel"))
	_ = w.Close()
	resp, body := doRequest(t, http.MethodPost, ts.URL+"/api/v1/convert", testToken, w.FormDataContentType(), buf.Bytes())
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("status = %d body=%s", resp.StatusCode, body)
	}
	if fc.lastReq.FileName != "sheet.xlsx" {
		t.Fatalf("filename = %q", fc.lastReq.FileName)
	}

	fc.err = convert.ErrUnsupported
	resp, body = doRequest(t, http.MethodPost, ts.URL+"/api/v1/convert?filename=bad.bin", testToken, "application/octet-stream", []byte("x"))
	if resp.StatusCode != http.StatusBadRequest {
		t.Fatalf("unsupported status = %d body=%s", resp.StatusCode, body)
	}
	fc.err = convert.ErrUnavailable
	resp, _ = doRequest(t, http.MethodPost, ts.URL+"/api/v1/convert?filename=a.docx", testToken, "application/octet-stream", []byte("x"))
	if resp.StatusCode != http.StatusServiceUnavailable {
		t.Fatalf("unavailable status = %d", resp.StatusCode)
	}
	fc.err = convert.ErrTooLarge
	resp, _ = doRequest(t, http.MethodPost, ts.URL+"/api/v1/convert?filename=a.docx", testToken, "application/octet-stream", []byte("x"))
	if resp.StatusCode != http.StatusRequestEntityTooLarge {
		t.Fatalf("too large status = %d", resp.StatusCode)
	}
}

func TestDefaultPrinterIsSavedAndAppliedToJobs(t *testing.T) {
	store, err := jobs.NewStore(filepath.Join(t.TempDir(), "jobs"))
	if err != nil {
		t.Fatalf("NewStore: %v", err)
	}
	manager := jobs.NewManager(store, printer.NewDryRun(), nil)
	saved := ""
	srv := New(Options{
		Token:   testToken,
		Manager: manager,
		PrinterList: func(ctx context.Context) ([]printer.Info, error) {
			return []printer.Info{
				{Name: "HP LaserJet", IsDefault: true, Status: "idle"},
				{Name: "PDF", Status: "idle"},
			}, nil
		},
		SavedPrinter: func() string { return saved },
		SetSavedPrinter: func(name string) error {
			saved = name
			manager.SetDefaultPrinter(name)
			return nil
		},
	})
	ts := httptest.NewServer(srv.Handler())
	defer ts.Close()

	resp, body := doRequest(t, http.MethodPut, ts.URL+"/api/v1/printers/default", testToken, "application/json", []byte(`{"name":"PDF"}`))
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("set default = %d %s", resp.StatusCode, body)
	}
	var updated struct {
		Default string `json:"default"`
		Saved   string `json:"saved"`
	}
	if err := json.Unmarshal(body, &updated); err != nil {
		t.Fatal(err)
	}
	if updated.Default != "PDF" || updated.Saved != "PDF" || saved != "PDF" {
		t.Fatalf("updated = %+v saved=%q", updated, saved)
	}

	resp, body = doRequest(t, http.MethodGet, ts.URL+"/api/v1/printers", testToken, "", nil)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("printers = %d %s", resp.StatusCode, body)
	}
	var list struct {
		Printers []printer.Info `json:"printers"`
		Default  string         `json:"default"`
		Saved    string         `json:"saved"`
	}
	if err := json.Unmarshal(body, &list); err != nil {
		t.Fatal(err)
	}
	if list.Default != "PDF" || list.Saved != "PDF" {
		t.Fatalf("printer list = %+v", list)
	}

	// A job without an explicit printer must use the saved shop default.
	resp, body = doRequest(t, http.MethodPost, ts.URL+"/api/v1/jobs?title=Default%20job", testToken, "application/pdf", pdfBytes)
	if resp.StatusCode != http.StatusCreated {
		t.Fatalf("create job = %d %s", resp.StatusCode, body)
	}
	env := decode(t, body)
	if env.Job == nil || env.Job.Printer != "PDF" {
		t.Fatalf("job = %+v", env.Job)
	}

	// Clearing the default printer is allowed; listing falls back to the PC default.
	resp, body = doRequest(t, http.MethodPut, ts.URL+"/api/v1/printers/default?name=", testToken, "", nil)
	if resp.StatusCode != http.StatusOK || saved != "" {
		t.Fatalf("clear default = %d %s saved=%q", resp.StatusCode, body, saved)
	}
	resp, body = doRequest(t, http.MethodGet, ts.URL+"/api/v1/printers", testToken, "", nil)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("printers after clear = %d %s", resp.StatusCode, body)
	}
	var cleared struct {
		Printers []printer.Info `json:"printers"`
		Default  string         `json:"default"`
		Saved    string         `json:"saved"`
	}
	if err := json.Unmarshal(body, &cleared); err != nil {
		t.Fatal(err)
	}
	if cleared.Default != "HP LaserJet" || cleared.Saved != "" {
		t.Fatalf("printer list after clear = %+v", cleared)
	}
}

func TestDefaultPrinterUnavailableWithoutSetter(t *testing.T) {
	_, ts := newTestServer(t)
	resp, body := doRequest(t, http.MethodPut, ts.URL+"/api/v1/printers/default", testToken, "application/json", []byte(`{"name":"PDF"}`))
	if resp.StatusCode != http.StatusServiceUnavailable || !strings.Contains(string(body), "not available") {
		t.Fatalf("set default without setter = %d %s", resp.StatusCode, body)
	}
}

type fakeInbox struct {
	items     []relay.InboxItem
	files     map[string]relay.InboxFile
	deleted   []string
	listErr   error
	fileErr   error
	deleteErr error
}

func (f *fakeInbox) ListInbox(ctx context.Context) ([]relay.InboxItem, error) {
	if f.listErr != nil {
		return nil, f.listErr
	}
	return f.items, nil
}

func (f *fakeInbox) DownloadInbox(ctx context.Context, id string) (relay.InboxFile, error) {
	if f.fileErr != nil {
		return relay.InboxFile{}, f.fileErr
	}
	file, ok := f.files[id]
	if !ok {
		return relay.InboxFile{}, errors.New("not found")
	}
	return file, nil
}

func (f *fakeInbox) DeleteInbox(ctx context.Context, id string) error {
	if f.deleteErr != nil {
		return f.deleteErr
	}
	f.deleted = append(f.deleted, id)
	return nil
}

func TestInboxProxyThroughRelayClient(t *testing.T) {
	fakeRelay := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Authorization") != "Bearer relay-agent-token" {
			w.WriteHeader(http.StatusUnauthorized)
			_, _ = io.WriteString(w, `{"error":"invalid or missing agent token"}`)
			return
		}
		base := "/api/v1/shops/shop-1/inbox"
		switch {
		case r.Method == http.MethodGet && r.URL.Path == base:
			w.Header().Set("Content-Type", "application/json")
			_, _ = io.WriteString(w, `{"items":[{"id":"item-1","shopId":"shop-1","title":"Aadhaar scan","fileName":"aadhaar scan.pdf","contentType":"application/pdf","kind":"pdf","bytes":8,"createdAt":100,"expiresAt":200}]}`)
		case r.Method == http.MethodGet && r.URL.Path == base+"/item-1/file":
			w.Header().Set("Content-Type", "application/pdf")
			w.Header().Set("X-File-Name", url.QueryEscape("aadhaar scan.pdf"))
			_, _ = io.WriteString(w, "%PDF-1.4")
		case r.Method == http.MethodDelete && r.URL.Path == base+"/item-1":
			w.Header().Set("Content-Type", "application/json")
			_, _ = io.WriteString(w, `{"deleted":true,"id":"item-1"}`)
		default:
			w.Header().Set("Content-Type", "application/json")
			w.WriteHeader(http.StatusNotFound)
			_, _ = io.WriteString(w, `{"error":"inbox item not found"}`)
		}
	}))
	defer fakeRelay.Close()

	client, err := relay.New(relay.Options{
		BaseURL:    fakeRelay.URL,
		ShopID:     "shop-1",
		Token:      "relay-agent-token",
		HTTPClient: fakeRelay.Client(),
	})
	if err != nil {
		t.Fatalf("relay.New: %v", err)
	}
	srv := New(Options{Token: testToken, Inbox: client})
	ts := httptest.NewServer(srv.Handler())
	defer ts.Close()

	resp, body := doRequest(t, http.MethodGet, ts.URL+"/api/v1/inbox", testToken, "", nil)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("list inbox = %d %s", resp.StatusCode, body)
	}
	var listed struct {
		Items      []relay.InboxItem `json:"items"`
		Configured bool              `json:"configured"`
	}
	if err := json.Unmarshal(body, &listed); err != nil {
		t.Fatal(err)
	}
	if !listed.Configured || len(listed.Items) != 1 || listed.Items[0].ID != "item-1" || listed.Items[0].Title != "Aadhaar scan" {
		t.Fatalf("inbox list = %+v", listed)
	}

	resp, body = doRequest(t, http.MethodGet, ts.URL+"/api/v1/inbox/item-1/file", testToken, "", nil)
	if resp.StatusCode != http.StatusOK || string(body) != "%PDF-1.4" || resp.Header.Get("Content-Type") != "application/pdf" {
		t.Fatalf("inbox file = %d %q %s", resp.StatusCode, body, resp.Header.Get("Content-Type"))
	}

	resp, body = doRequest(t, http.MethodDelete, ts.URL+"/api/v1/inbox/item-1", testToken, "", nil)
	if resp.StatusCode != http.StatusOK || !strings.Contains(string(body), `"deleted":true`) {
		t.Fatalf("delete inbox = %d %s", resp.StatusCode, body)
	}

	// Relay 404 is translated into a friendly expired-file message.
	resp, body = doRequest(t, http.MethodGet, ts.URL+"/api/v1/inbox/missing/file", testToken, "", nil)
	if resp.StatusCode != http.StatusNotFound || !strings.Contains(string(body), "no longer available") {
		t.Fatalf("missing inbox file = %d %s", resp.StatusCode, body)
	}
}

func TestInboxUnavailableWithoutRelay(t *testing.T) {
	_, ts := newTestServer(t)
	resp, body := doRequest(t, http.MethodGet, ts.URL+"/api/v1/inbox", testToken, "", nil)
	if resp.StatusCode != http.StatusOK || !strings.Contains(string(body), `"configured":false`) {
		t.Fatalf("list inbox without relay = %d %s", resp.StatusCode, body)
	}
	resp, body = doRequest(t, http.MethodGet, ts.URL+"/api/v1/inbox/item-1/file", testToken, "", nil)
	if resp.StatusCode != http.StatusServiceUnavailable || !strings.Contains(string(body), "relay is not configured") {
		t.Fatalf("inbox file without relay = %d %s", resp.StatusCode, body)
	}
	resp, body = doRequest(t, http.MethodDelete, ts.URL+"/api/v1/inbox/item-1", testToken, "", nil)
	if resp.StatusCode != http.StatusServiceUnavailable {
		t.Fatalf("delete inbox without relay = %d %s", resp.StatusCode, body)
	}
}

func TestInboxProxyMapsRelayAuthErrors(t *testing.T) {
	fakeInbox := &fakeInbox{fileErr: errors.New("relay unreachable")}
	srv := New(Options{Token: testToken, Inbox: fakeInbox})
	ts := httptest.NewServer(srv.Handler())
	defer ts.Close()
	resp, body := doRequest(t, http.MethodGet, ts.URL+"/api/v1/inbox/item-1/file", testToken, "", nil)
	if resp.StatusCode != http.StatusBadGateway || !strings.Contains(string(body), "Could not reach the DocStudio relay") {
		t.Fatalf("relay error = %d %s", resp.StatusCode, body)
	}
}

func TestSoftwareEndpointsServeAndInstall(t *testing.T) {
	dir := t.TempDir()
	exe := filepath.Join(dir, "docstudio-agent.exe")
	exeBytes := []byte("MZ test agent executable")
	if err := os.WriteFile(exe, exeBytes, 0o700); err != nil {
		t.Fatalf("write exe: %v", err)
	}
	soft := &software.Service{
		ExePath:      exe,
		ConfigPath:   filepath.Join(dir, "config.json"),
		BaseDir:      filepath.Join(dir, "appdata"),
		GOOS:         "windows",
		DownloadName: "docstudio-agent.exe",
	}
	savedPrinter := ""
	srv := New(Options{
		Token:    testToken,
		Software: soft,
		SetSavedPrinter: func(name string) error {
			savedPrinter = name
			return nil
		},
	})
	ts := httptest.NewServer(srv.Handler())
	defer ts.Close()

	resp, body := doRequest(t, http.MethodGet, ts.URL+"/api/v1/software", testToken, "", nil)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("software info = %d %s", resp.StatusCode, body)
	}
	var infoEnvelope struct {
		Software software.Info `json:"software"`
	}
	if err := json.Unmarshal(body, &infoEnvelope); err != nil {
		t.Fatal(err)
	}
	info := infoEnvelope.Software
	if !info.Available || info.FileName != "docstudio-agent.exe" || info.SizeBytes != int64(len(exeBytes)) || info.Autostart {
		t.Fatalf("software info = %+v", info)
	}

	resp, body = doRequest(t, http.MethodGet, ts.URL+"/api/v1/software/download", testToken, "", nil)
	if resp.StatusCode != http.StatusOK || !bytes.Equal(body, exeBytes) {
		t.Fatalf("software download = %d %q", resp.StatusCode, body)
	}
	if cd := resp.Header.Get("Content-Disposition"); !strings.Contains(cd, "docstudio-agent.exe") {
		t.Fatalf("content-disposition = %q", cd)
	}

	resp, body = doRequest(t, http.MethodPost, ts.URL+"/api/v1/software/install", testToken, "application/json", []byte(`{"printer":"HP LaserJet"}`))
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("software install = %d %s", resp.StatusCode, body)
	}
	var installed struct {
		Installed      bool          `json:"installed"`
		Autostart      bool          `json:"autostart"`
		AutostartPath  string        `json:"autostartPath"`
		Message        string        `json:"message"`
		DefaultPrinter string        `json:"defaultPrinter"`
		Software       software.Info `json:"software"`
	}
	if err := json.Unmarshal(body, &installed); err != nil {
		t.Fatal(err)
	}
	if !installed.Installed || !installed.Autostart || installed.DefaultPrinter != "HP LaserJet" || savedPrinter != "HP LaserJet" {
		t.Fatalf("install result = %+v saved=%q", installed, savedPrinter)
	}
	if !installed.Software.Autostart || !strings.HasSuffix(installed.AutostartPath, "DocStudioAgent.cmd") {
		t.Fatalf("install software info = %+v path=%q", installed.Software, installed.AutostartPath)
	}
	if _, err := os.Stat(installed.AutostartPath); err != nil {
		t.Fatalf("autostart file missing: %v", err)
	}

	resp, body = doRequest(t, http.MethodGet, ts.URL+"/api/v1/software", testToken, "", nil)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("software info after install = %d %s", resp.StatusCode, body)
	}
	if err := json.Unmarshal(body, &infoEnvelope); err != nil {
		t.Fatal(err)
	}
	if !infoEnvelope.Software.Autostart {
		t.Fatalf("software info after install = %+v", infoEnvelope.Software)
	}
}
