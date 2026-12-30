package relay

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"docstudio.local/agent/internal/jobs"
	"docstudio.local/agent/internal/printer"
)

const (
	testShopID = "0123456789abcdef"
	testToken  = "agent-secret-token"
)

type testBackend struct {
	mu     sync.Mutex
	prints []printer.Request
	err    error
	delay  time.Duration
}

func (b *testBackend) Name() string { return "test" }
func (b *testBackend) List(ctx context.Context) ([]printer.Info, error) {
	return []printer.Info{{Name: "Test Printer", IsDefault: true, Status: "idle"}}, nil
}
func (b *testBackend) Print(ctx context.Context, req printer.Request) error {
	b.mu.Lock()
	b.prints = append(b.prints, req)
	err, delay := b.err, b.delay
	b.mu.Unlock()
	if delay > 0 {
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-time.After(delay):
		}
	}
	return err
}
func (b *testBackend) count() int {
	b.mu.Lock()
	defer b.mu.Unlock()
	return len(b.prints)
}
func (b *testBackend) last() printer.Request {
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.prints[len(b.prints)-1]
}

type fakeReport struct {
	ID     string
	Status string
	Error  string
}

type fakeRelay struct {
	t      *testing.T
	token  string
	shopID string

	mu               sync.Mutex
	jobs             map[string]*Job
	order            []string
	files            map[string][]byte
	reports          []fakeReport
	claimConflicts   map[string]int
	missingFiles     map[string]bool
	failStatus       int
	statusAttempts   int
	claimCount       int
	downloadCount    int
	listCount        int
	badAuth          int
	unauthorizedTest bool

	inboxItems   map[string]*InboxItem
	inboxOrder   []string
	inboxFiles   map[string][]byte
	inboxDeletes int
}

func newFakeRelay(t *testing.T) *fakeRelay {
	t.Helper()
	return &fakeRelay{
		t:              t,
		token:          testToken,
		shopID:         testShopID,
		jobs:           map[string]*Job{},
		files:          map[string][]byte{},
		claimConflicts: map[string]int{},
		missingFiles:   map[string]bool{},
		inboxItems:     map[string]*InboxItem{},
		inboxFiles:     map[string][]byte{},
	}
}

func (f *fakeRelay) addInboxItem(item InboxItem, data []byte) {
	f.mu.Lock()
	defer f.mu.Unlock()
	if _, exists := f.inboxItems[item.ID]; !exists {
		f.inboxOrder = append(f.inboxOrder, item.ID)
	}
	copyItem := item
	f.inboxItems[item.ID] = &copyItem
	f.inboxFiles[item.ID] = append([]byte(nil), data...)
}

func (f *fakeRelay) addJob(job Job, pdf []byte) {
	f.mu.Lock()
	defer f.mu.Unlock()
	job.Status = "queued"
	if job.SHA256 == "" && pdf != nil {
		sum := sha256.Sum256(pdf)
		job.SHA256 = hex.EncodeToString(sum[:])
	}
	if job.Copies == 0 {
		job.Copies = 1
	}
	if _, exists := f.jobs[job.ID]; !exists {
		f.order = append(f.order, job.ID)
	}
	copyJob := job
	f.jobs[job.ID] = &copyJob
	if pdf != nil {
		f.files[job.ID] = append([]byte(nil), pdf...)
	}
}

// expireLease puts a printing job back in the queue, like the relay does when
// an agent's lease runs out.
func (f *fakeRelay) expireLease(id string) {
	f.mu.Lock()
	defer f.mu.Unlock()
	if job := f.jobs[id]; job != nil && job.Status == "printing" {
		job.Status = "queued"
	}
}

func (f *fakeRelay) jobStatus(id string) string {
	f.mu.Lock()
	defer f.mu.Unlock()
	if job := f.jobs[id]; job != nil {
		return job.Status
	}
	return ""
}

func (f *fakeRelay) snapshot() (reports []fakeReport, claims, downloads, lists, badAuth int) {
	f.mu.Lock()
	defer f.mu.Unlock()
	return append([]fakeReport(nil), f.reports...), f.claimCount, f.downloadCount, f.listCount, f.badAuth
}

func writeFakeJSON(w http.ResponseWriter, status int, value any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(value)
}

func (f *fakeRelay) handler() http.Handler {
	prefix := "/api/v1/shops/" + f.shopID + "/agent/jobs"
	inboxPrefix := "/api/v1/shops/" + f.shopID + "/inbox"
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		auth := r.Header.Get("Authorization")
		if f.unauthorizedTest {
			auth = ""
		}
		if auth != "Bearer "+f.token {
			f.mu.Lock()
			f.badAuth++
			f.mu.Unlock()
			writeFakeJSON(w, http.StatusUnauthorized, map[string]string{"error": "invalid or missing agent token"})
			return
		}
		if r.URL.Path == inboxPrefix && r.Method == http.MethodGet {
			f.mu.Lock()
			defer f.mu.Unlock()
			items := make([]InboxItem, 0, len(f.inboxOrder))
			for _, id := range f.inboxOrder {
				if item := f.inboxItems[id]; item != nil {
					items = append(items, *item)
				}
			}
			// Newest first, matching the relay's inbox API.
			for i, j := 0, len(items)-1; i < j; i, j = i+1, j-1 {
				items[i], items[j] = items[j], items[i]
			}
			writeFakeJSON(w, http.StatusOK, map[string]any{"items": items})
			return
		}
		if strings.HasPrefix(r.URL.Path, inboxPrefix+"/") {
			parts := strings.Split(strings.TrimPrefix(r.URL.Path, inboxPrefix+"/"), "/")
			id := parts[0]
			f.mu.Lock()
			defer f.mu.Unlock()
			item := f.inboxItems[id]
			if item == nil {
				writeFakeJSON(w, http.StatusNotFound, map[string]string{"error": "inbox item not found"})
				return
			}
			switch {
			case len(parts) == 2 && parts[1] == "file" && r.Method == http.MethodGet:
				w.Header().Set("Content-Type", item.ContentType)
				w.Header().Set("X-File-Name", url.QueryEscape(item.FileName))
				w.WriteHeader(http.StatusOK)
				_, _ = w.Write(f.inboxFiles[id])
			case len(parts) == 1 && r.Method == http.MethodDelete:
				delete(f.inboxItems, id)
				delete(f.inboxFiles, id)
				f.inboxDeletes++
				writeFakeJSON(w, http.StatusOK, map[string]any{"deleted": true, "id": id})
			default:
				writeFakeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "method not allowed"})
			}
			return
		}
		if r.URL.Path == prefix && r.Method == http.MethodGet {
			f.mu.Lock()
			defer f.mu.Unlock()
			f.listCount++
			list := make([]Job, 0)
			for _, id := range f.order {
				if job := f.jobs[id]; job != nil && job.Status == "queued" {
					list = append(list, *job)
				}
			}
			writeFakeJSON(w, http.StatusOK, map[string]any{"jobs": list, "leaseSeconds": 120})
			return
		}
		if !strings.HasPrefix(r.URL.Path, prefix+"/") {
			writeFakeJSON(w, http.StatusNotFound, map[string]string{"error": "not found"})
			return
		}
		parts := strings.Split(strings.TrimPrefix(r.URL.Path, prefix+"/"), "/")
		if len(parts) != 2 {
			writeFakeJSON(w, http.StatusNotFound, map[string]string{"error": "not found"})
			return
		}
		id, action := parts[0], parts[1]

		f.mu.Lock()
		defer f.mu.Unlock()
		job := f.jobs[id]
		if job == nil {
			writeFakeJSON(w, http.StatusNotFound, map[string]string{"error": "job not found"})
			return
		}
		switch {
		case action == "claim" && r.Method == http.MethodPost:
			f.claimCount++
			if f.claimConflicts[id] > 0 {
				f.claimConflicts[id]--
				writeFakeJSON(w, http.StatusConflict, map[string]string{"error": "job is already being printed"})
				return
			}
			if job.Status != "queued" {
				writeFakeJSON(w, http.StatusConflict, map[string]string{"error": "job is " + job.Status})
				return
			}
			job.Status = "printing"
			job.Attempts++
			writeFakeJSON(w, http.StatusOK, map[string]any{"job": *job, "leaseSeconds": 120})
		case action == "file" && r.Method == http.MethodGet:
			f.downloadCount++
			if f.missingFiles[id] || job.Status != "printing" {
				writeFakeJSON(w, http.StatusNotFound, map[string]string{"error": "file is no longer available"})
				return
			}
			w.Header().Set("Content-Type", "application/pdf")
			w.Header().Set("X-Content-Sha256", job.SHA256)
			w.WriteHeader(http.StatusOK)
			_, _ = w.Write(f.files[id])
		case action == "status" && r.Method == http.MethodPost:
			f.statusAttempts++
			if f.failStatus > 0 {
				f.failStatus--
				writeFakeJSON(w, http.StatusServiceUnavailable, map[string]string{"error": "relay storage error. Try again."})
				return
			}
			var body struct {
				Status string `json:"status"`
				Error  string `json:"error"`
			}
			if err := json.NewDecoder(r.Body).Decode(&body); err != nil {
				writeFakeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid JSON body"})
				return
			}
			if body.Status != "done" && body.Status != "failed" && body.Status != "cancelled" {
				writeFakeJSON(w, http.StatusBadRequest, map[string]string{"error": "status must be done, failed or cancelled"})
				return
			}
			f.reports = append(f.reports, fakeReport{ID: id, Status: body.Status, Error: body.Error})
			job.Status = body.Status
			job.Error = body.Error
			writeFakeJSON(w, http.StatusOK, map[string]any{"job": *job})
		default:
			writeFakeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "method not allowed"})
		}
	})
}

type testRig struct {
	relay   *fakeRelay
	client  *Client
	backend *testBackend
	store   *jobs.Store
	manager *jobs.Manager
}

func newTestRig(t *testing.T) *testRig {
	t.Helper()
	relay := newFakeRelay(t)
	server := httptest.NewServer(relay.handler())
	t.Cleanup(server.Close)

	client, err := New(Options{
		BaseURL:      server.URL + "/",
		ShopID:       testShopID,
		Token:        testToken,
		PollInterval: 5 * time.Millisecond,
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	client.retryDelay = time.Millisecond

	store, err := jobs.NewStore(filepath.Join(t.TempDir(), "jobs"))
	if err != nil {
		t.Fatalf("NewStore: %v", err)
	}
	backend := &testBackend{}
	manager := jobs.NewManager(store, backend, nil)
	runCtx, cancel := context.WithCancel(context.Background())
	done := make(chan struct{})
	go func() {
		defer close(done)
		manager.Run(runCtx)
	}()
	t.Cleanup(func() {
		cancel()
		<-done
	})
	return &testRig{relay: relay, client: client, backend: backend, store: store, manager: manager}
}

func samplePDF(tag string) []byte {
	return []byte("%PDF-1.4\n% DocStudio relay agent test " + tag + "\n1 0 obj\n<< /Type /Catalog >>\nendobj\ntrailer\n<< /Root 1 0 R >>\n%%EOF\n")
}

func TestNewValidatesOptionsAndNormalisesBaseURL(t *testing.T) {
	cases := []struct {
		name string
		opts Options
	}{
		{"empty url", Options{ShopID: "shop", Token: "tok"}},
		{"bad scheme", Options{BaseURL: "ftp://relay.test", ShopID: "shop", Token: "tok"}},
		{"missing host", Options{BaseURL: "https://", ShopID: "shop", Token: "tok"}},
		{"missing shop", Options{BaseURL: "https://relay.test", Token: "tok"}},
		{"missing token", Options{BaseURL: "https://relay.test", ShopID: "shop"}},
	}
	for _, tc := range cases {
		if _, err := New(tc.opts); err == nil {
			t.Fatalf("%s: expected an error", tc.name)
		}
	}

	client, err := New(Options{BaseURL: "  https://relay.example.com///  ", ShopID: " shop1 ", Token: " tok "})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	if client.BaseURL() != "https://relay.example.com" || client.ShopID() != "shop1" {
		t.Fatalf("normalised values: %q %q", client.BaseURL(), client.ShopID())
	}
	if client.PollInterval() != DefaultPollInterval {
		t.Fatalf("poll interval = %v, want %v", client.PollInterval(), DefaultPollInterval)
	}
	custom, err := New(Options{BaseURL: "http://127.0.0.1:8787", ShopID: "s", Token: "t", PollInterval: time.Second})
	if err != nil || custom.PollInterval() != time.Second {
		t.Fatalf("custom poll interval: %v, %v", custom, err)
	}
}

func TestProcessOnceClaimsDownloadsPrintsAndReportsDone(t *testing.T) {
	rig := newTestRig(t)
	pdf := samplePDF("happy")
	rig.relay.addJob(Job{
		ID:       "job-1",
		Title:    "Passport copy",
		FileName: "passport.pdf",
		Copies:   2,
		Color:    false,
		Duplex:   true,
		Paper:    "Letter",
	}, pdf)

	handled, err := rig.client.ProcessOnce(context.Background(), rig.manager)
	if err != nil || !handled {
		t.Fatalf("ProcessOnce = %v, %v; want true, nil", handled, err)
	}

	if got := rig.backend.count(); got != 1 {
		t.Fatalf("backend printed %d job(s), want 1", got)
	}
	req := rig.backend.last()
	if req.Title != "Passport copy" || req.Copies != 2 || req.Duplex != true || req.Color != false || req.Paper != "Letter" || req.Printer != "" {
		t.Fatalf("unexpected print request: %+v", req)
	}
	stored, err := os.ReadFile(req.FilePath)
	if err != nil {
		t.Fatalf("printed file was not kept in the local spool: %v", err)
	}
	if string(stored) != string(pdf) {
		t.Fatalf("printed PDF differs from the relay download")
	}

	local := rig.store.List()
	if len(local) != 1 {
		t.Fatalf("local jobs = %d, want 1", len(local))
	}
	if local[0].Status != jobs.StatusDone || local[0].Source != "relay" || local[0].FileName != "passport.pdf" {
		t.Fatalf("unexpected local job: %+v", local[0])
	}

	reports, claims, downloads, lists, badAuth := rig.relay.snapshot()
	if len(reports) != 1 || reports[0] != (fakeReport{ID: "job-1", Status: "done", Error: ""}) {
		t.Fatalf("reports = %+v", reports)
	}
	if claims != 1 || downloads != 1 || lists != 1 || badAuth != 0 {
		t.Fatalf("relay counters: claims=%d downloads=%d lists=%d badAuth=%d", claims, downloads, lists, badAuth)
	}
	if status := rig.relay.jobStatus("job-1"); status != "done" {
		t.Fatalf("relay job status = %q, want done", status)
	}

	// Nothing left to do.
	handled, err = rig.client.ProcessOnce(context.Background(), rig.manager)
	if err != nil || handled {
		t.Fatalf("second ProcessOnce = %v, %v; want false, nil", handled, err)
	}
	if rig.backend.count() != 1 {
		t.Fatalf("second poll printed again: %d", rig.backend.count())
	}
}

func TestProcessOnceReportsPrintFailureWithBackendError(t *testing.T) {
	rig := newTestRig(t)
	rig.backend.err = errors.New("printer offline")
	rig.relay.addJob(Job{ID: "job-fail", Title: "Aadhaar", Copies: 1, Color: true}, samplePDF("fail"))

	handled, err := rig.client.ProcessOnce(context.Background(), rig.manager)
	if err != nil || !handled {
		t.Fatalf("ProcessOnce = %v, %v; want true, nil", handled, err)
	}
	reports, _, _, _, _ := rig.relay.snapshot()
	if len(reports) != 1 || reports[0].ID != "job-fail" || reports[0].Status != "failed" || !strings.Contains(reports[0].Error, "printer offline") {
		t.Fatalf("reports = %+v", reports)
	}
	if status := rig.relay.jobStatus("job-fail"); status != "failed" {
		t.Fatalf("relay job status = %q, want failed", status)
	}
	local := rig.store.List()
	if len(local) != 1 || local[0].Status != jobs.StatusFailed {
		t.Fatalf("local jobs = %+v", local)
	}
}

func TestProcessOnceSkipsJobsClaimedByAnotherAgent(t *testing.T) {
	rig := newTestRig(t)
	rig.relay.addJob(Job{ID: "job-a", Title: "First", Copies: 1, Color: true}, samplePDF("a"))
	rig.relay.addJob(Job{ID: "job-b", Title: "Second", Copies: 1, Color: true}, samplePDF("b"))
	rig.relay.claimConflicts["job-a"] = 1

	handled, err := rig.client.ProcessOnce(context.Background(), rig.manager)
	if err != nil || !handled {
		t.Fatalf("ProcessOnce = %v, %v; want true, nil", handled, err)
	}
	if got := rig.backend.last().Title; got != "Second" {
		t.Fatalf("printed %q, want Second after job-a conflict", got)
	}
	reports, claims, _, _, _ := rig.relay.snapshot()
	if claims != 2 {
		t.Fatalf("claim attempts = %d, want 2", claims)
	}
	if len(reports) != 1 || reports[0].ID != "job-b" {
		t.Fatalf("reports = %+v", reports)
	}
	if status := rig.relay.jobStatus("job-a"); status != "queued" {
		t.Fatalf("job-a status = %q, want queued", status)
	}

	// job-a is picked up on the next poll.
	handled, err = rig.client.ProcessOnce(context.Background(), rig.manager)
	if err != nil || !handled {
		t.Fatalf("second ProcessOnce = %v, %v; want true, nil", handled, err)
	}
	if got := rig.backend.last().Title; got != "First" {
		t.Fatalf("printed %q, want First", got)
	}
	if rig.backend.count() != 2 {
		t.Fatalf("backend count = %d, want 2", rig.backend.count())
	}
}

func TestProcessOnceRejectsChecksumMismatchWithoutPrinting(t *testing.T) {
	rig := newTestRig(t)
	rig.relay.addJob(Job{
		ID:     "job-tampered",
		Title:  "Tampered",
		SHA256: strings.Repeat("0", 64),
		Copies: 1,
		Color:  true,
	}, samplePDF("tampered"))

	handled, err := rig.client.ProcessOnce(context.Background(), rig.manager)
	if err != nil || !handled {
		t.Fatalf("ProcessOnce = %v, %v; want true, nil", handled, err)
	}
	if rig.backend.count() != 0 {
		t.Fatalf("tampered PDF was sent to the printer")
	}
	if len(rig.store.List()) != 0 {
		t.Fatalf("tampered PDF was stored locally")
	}
	reports, _, _, _, _ := rig.relay.snapshot()
	if len(reports) != 1 || reports[0].Status != "failed" || !strings.Contains(strings.ToLower(reports[0].Error), "integrity") {
		t.Fatalf("reports = %+v", reports)
	}
}

func TestProcessOnceReportsMissingFileAsFailed(t *testing.T) {
	rig := newTestRig(t)
	rig.relay.addJob(Job{ID: "job-gone", Title: "Gone", Copies: 1, Color: true}, samplePDF("gone"))
	rig.relay.missingFiles["job-gone"] = true

	handled, err := rig.client.ProcessOnce(context.Background(), rig.manager)
	if err != nil || !handled {
		t.Fatalf("ProcessOnce = %v, %v; want true, nil", handled, err)
	}
	if rig.backend.count() != 0 {
		t.Fatalf("missing file was printed")
	}
	reports, _, _, _, _ := rig.relay.snapshot()
	if len(reports) != 1 || reports[0].Status != "failed" || reports[0].Error == "" {
		t.Fatalf("reports = %+v", reports)
	}
}

func TestProcessOnceReportsInvalidPDFFromRelayAsFailed(t *testing.T) {
	rig := newTestRig(t)
	rig.relay.addJob(Job{ID: "job-badpdf", Title: "Bad", Copies: 1, Color: true}, []byte("this is not a pdf at all"))

	handled, err := rig.client.ProcessOnce(context.Background(), rig.manager)
	if err != nil || !handled {
		t.Fatalf("ProcessOnce = %v, %v; want true, nil", handled, err)
	}
	if rig.backend.count() != 0 {
		t.Fatalf("invalid PDF was printed")
	}
	reports, _, _, _, _ := rig.relay.snapshot()
	if len(reports) != 1 || reports[0].Status != "failed" || !strings.Contains(reports[0].Error, "valid PDF") {
		t.Fatalf("reports = %+v", reports)
	}
}

func TestUndeliveredStatusIsReportedOnReclaimWithoutReprinting(t *testing.T) {
	rig := newTestRig(t)
	rig.relay.addJob(Job{ID: "job-retry", Title: "Retry", Copies: 1, Color: true}, samplePDF("retry"))
	rig.relay.mu.Lock()
	rig.relay.failStatus = 10 // more than one ProcessOnce can retry
	rig.relay.mu.Unlock()

	handled, err := rig.client.ProcessOnce(context.Background(), rig.manager)
	if !handled || err == nil {
		t.Fatalf("ProcessOnce = %v, %v; want true and a reporting error", handled, err)
	}
	if rig.backend.count() != 1 {
		t.Fatalf("printed %d time(s), want 1", rig.backend.count())
	}
	if status := rig.relay.jobStatus("job-retry"); status != "printing" {
		t.Fatalf("relay still thinks job is %q, want printing", status)
	}
	rig.relay.mu.Lock()
	attempts := rig.relay.statusAttempts
	rig.relay.failStatus = 0
	rig.relay.mu.Unlock()
	if attempts != 4 {
		t.Fatalf("status attempts = %d, want 4 (initial + 3 retries)", attempts)
	}

	// The relay's lease expires and the job is offered again.
	rig.relay.expireLease("job-retry")
	handled, err = rig.client.ProcessOnce(context.Background(), rig.manager)
	if err != nil || !handled {
		t.Fatalf("reclaim ProcessOnce = %v, %v; want true, nil", handled, err)
	}
	if rig.backend.count() != 1 {
		t.Fatalf("reclaimed job was printed again: %d prints", rig.backend.count())
	}
	reports, _, downloads, _, _ := rig.relay.snapshot()
	if downloads != 1 {
		t.Fatalf("reclaimed job was downloaded again: %d downloads", downloads)
	}
	if len(reports) != 1 || reports[0].ID != "job-retry" || reports[0].Status != "done" {
		t.Fatalf("reports = %+v", reports)
	}
	if len(rig.client.unreported) != 0 {
		t.Fatalf("unreported outcomes left: %v", rig.client.unreported)
	}
	if status := rig.relay.jobStatus("job-retry"); status != "done" {
		t.Fatalf("relay job status = %q, want done", status)
	}
}

func TestListErrorsIncludeStatusAndMessage(t *testing.T) {
	rig := newTestRig(t)
	rig.client.token = "wrong-token"

	handled, err := rig.client.ProcessOnce(context.Background(), rig.manager)
	if handled || err == nil {
		t.Fatalf("ProcessOnce = %v, %v; want false and an error", handled, err)
	}
	var he *httpError
	if !errors.As(err, &he) {
		t.Fatalf("error type = %T, want *httpError", err)
	}
	if he.Status != http.StatusUnauthorized || he.Message != "invalid or missing agent token" {
		t.Fatalf("httpError = %+v", he)
	}
	if !strings.Contains(err.Error(), "401") {
		t.Fatalf("error text = %q", err.Error())
	}
	_, _, _, _, badAuth := rig.relay.snapshot()
	if badAuth != 1 {
		t.Fatalf("unauthorised requests = %d, want 1", badAuth)
	}
}

func TestWaitTerminalHonoursContextCancellation(t *testing.T) {
	rig := newTestRig(t)
	rig.backend.delay = 5 * time.Second
	rig.relay.addJob(Job{ID: "job-slow", Title: "Slow", Copies: 1, Color: true}, samplePDF("slow"))

	ctx, cancel := context.WithTimeout(context.Background(), 150*time.Millisecond)
	defer cancel()
	handled, err := rig.client.ProcessOnce(ctx, rig.manager)
	if !handled || !errors.Is(err, context.DeadlineExceeded) {
		t.Fatalf("ProcessOnce = %v, %v; want true and DeadlineExceeded", handled, err)
	}
	reports, _, _, _, _ := rig.relay.snapshot()
	if len(reports) != 0 {
		t.Fatalf("cancelled processing must not report a status: %+v", reports)
	}
	if len(rig.client.unreported) != 0 {
		t.Fatalf("cancelled processing must not keep an outcome: %v", rig.client.unreported)
	}
}

func TestRunPollsUntilCancelledAndProcessesQueuedJobs(t *testing.T) {
	rig := newTestRig(t)
	rig.relay.addJob(Job{ID: "job-run", Title: "Run loop", Copies: 3, Color: true, Paper: "A4"}, samplePDF("run"))

	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan struct{})
	go func() {
		defer close(done)
		rig.client.Run(ctx, rig.manager)
	}()

	deadline := time.Now().Add(10 * time.Second)
	for time.Now().Before(deadline) {
		if rig.relay.jobStatus("job-run") == "done" && rig.backend.count() == 1 {
			break
		}
		time.Sleep(5 * time.Millisecond)
	}
	cancel()
	select {
	case <-done:
	case <-time.After(2 * time.Second):
		t.Fatal("Run did not stop after cancellation")
	}
	if status := rig.relay.jobStatus("job-run"); status != "done" {
		t.Fatalf("relay job status = %q, want done", status)
	}
	if rig.backend.count() != 1 || rig.backend.last().Copies != 3 {
		t.Fatalf("backend prints = %d, last = %+v", rig.backend.count(), rig.backend.last())
	}
	_, _, _, lists, _ := rig.relay.snapshot()
	if lists < 1 {
		t.Fatalf("Run never listed jobs")
	}
}

func TestInboxListDownloadAndDelete(t *testing.T) {
	rig := newTestRig(t)
	rig.relay.addInboxItem(InboxItem{
		ID:          "inbox-old",
		ShopID:      testShopID,
		Title:       "Old photo",
		FileName:    "old photo.jpg",
		ContentType: "image/jpeg",
		Kind:        "image",
		Bytes:       4,
		CreatedAt:   100,
		ExpiresAt:   200,
	}, []byte("old!"))
	rig.relay.addInboxItem(InboxItem{
		ID:          "inbox-new",
		ShopID:      testShopID,
		Title:       "Aadhaar front",
		FileName:    "aadhaar scan.pdf",
		ContentType: "application/pdf",
		Kind:        "pdf",
		Bytes:       7,
		CreatedAt:   300,
		ExpiresAt:   400,
	}, []byte("%PDF-1.4"))

	items, err := rig.client.ListInbox(context.Background())
	if err != nil {
		t.Fatalf("ListInbox: %v", err)
	}
	if len(items) != 2 || items[0].ID != "inbox-new" || items[1].ID != "inbox-old" {
		t.Fatalf("inbox items = %+v", items)
	}
	if items[0].Title != "Aadhaar front" || items[0].Kind != "pdf" || items[0].ExpiresAt != 400 {
		t.Fatalf("first item = %+v", items[0])
	}

	file, err := rig.client.DownloadInbox(context.Background(), "inbox-old")
	if err != nil {
		t.Fatalf("DownloadInbox: %v", err)
	}
	if string(file.Data) != "old!" || file.ContentType != "image/jpeg" || file.FileName != "old photo.jpg" {
		t.Fatalf("downloaded file = %+v", file)
	}

	if err := rig.client.DeleteInbox(context.Background(), "inbox-new"); err != nil {
		t.Fatalf("DeleteInbox: %v", err)
	}
	if rig.relay.inboxDeletes != 1 {
		t.Fatalf("inbox deletes = %d, want 1", rig.relay.inboxDeletes)
	}
	_, err = rig.client.DownloadInbox(context.Background(), "inbox-new")
	if err == nil || StatusCode(err) != http.StatusNotFound {
		t.Fatalf("DownloadInbox after delete = %v (status %d), want 404", err, StatusCode(err))
	}
	if err := rig.client.DeleteInbox(context.Background(), "inbox-new"); err == nil || StatusCode(err) != http.StatusNotFound {
		t.Fatalf("DeleteInbox missing = %v, want 404", err)
	}
}
