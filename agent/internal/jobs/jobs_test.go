package jobs

import (
	"bytes"
	"context"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"docstudio.local/agent/internal/printer"
)

var samplePDF = []byte("%PDF-1.4\n1 0 obj\n<< /Type /Catalog >>\nendobj\n%%EOF\n")

type funcBackend struct {
	listFn  func(ctx context.Context) ([]printer.Info, error)
	printFn func(ctx context.Context, req printer.Request) error
}

func (f *funcBackend) Name() string { return "fake" }
func (f *funcBackend) List(ctx context.Context) ([]printer.Info, error) {
	if f.listFn != nil {
		return f.listFn(ctx)
	}
	return nil, nil
}
func (f *funcBackend) Print(ctx context.Context, req printer.Request) error {
	if f.printFn != nil {
		return f.printFn(ctx, req)
	}
	return nil
}

func newTestManager(t *testing.T, backend printer.Backend) (*Manager, *Store) {
	t.Helper()
	store, err := NewStore(filepath.Join(t.TempDir(), "jobs"))
	if err != nil {
		t.Fatalf("NewStore: %v", err)
	}
	if backend == nil {
		backend = printer.NewDryRun()
	}
	return NewManager(store, backend, nil), store
}

func TestSubmitStoresPDFAndMetadata(t *testing.T) {
	m, store := newTestManager(t, nil)
	job, err := m.Submit(Meta{
		Title:    " Passport sheet ",
		Printer:  " HP LaserJet ",
		Paper:    "A4",
		FileName: "sheet.pdf",
		Copies:   2,
		Duplex:   true,
		Color:    true,
	}, bytes.NewReader(samplePDF))
	if err != nil {
		t.Fatalf("Submit: %v", err)
	}
	if len(job.ID) != 16 {
		t.Fatalf("id = %q", job.ID)
	}
	if job.Title != "Passport sheet" || job.Printer != "HP LaserJet" || job.Paper != "A4" {
		t.Fatalf("job fields = %+v", job)
	}
	if job.Copies != 2 || !job.Duplex || !job.Color || job.Source != "api" || job.FileName != "sheet.pdf" {
		t.Fatalf("job options = %+v", job)
	}
	if job.Status != StatusQueued || job.Bytes != int64(len(samplePDF)) || job.Error != "" {
		t.Fatalf("job state = %+v", job)
	}
	if job.CreatedAt.IsZero() || job.UpdatedAt.IsZero() {
		t.Fatalf("timestamps missing: %+v", job)
	}
	path, ok := store.FilePath(job.ID)
	if !ok {
		t.Fatal("FilePath missing")
	}
	if data, err := os.ReadFile(path); err != nil || !bytes.Equal(data, samplePDF) {
		t.Fatalf("stored pdf = %q, %v", data, err)
	}
	if _, err := os.Stat(filepath.Join(store.Dir(), job.ID, metaFileName)); err != nil {
		t.Fatalf("meta.json missing: %v", err)
	}
	got, ok := store.Get(job.ID)
	if !ok || got != job {
		t.Fatalf("Get = %+v, %v", got, ok)
	}
}

func TestCreateValidation(t *testing.T) {
	m, store := newTestManager(t, nil)

	if _, err := m.Submit(Meta{}, bytes.NewReader([]byte("not a pdf"))); !errors.Is(err, ErrInvalidPDF) {
		t.Fatalf("non-PDF error = %v", err)
	}
	if _, err := m.Submit(Meta{}, bytes.NewReader(nil)); !errors.Is(err, ErrBadRequest) {
		t.Fatalf("empty error = %v", err)
	}
	if _, err := m.Submit(Meta{Copies: 100}, bytes.NewReader(samplePDF)); !errors.Is(err, ErrBadRequest) {
		t.Fatalf("copies error = %v", err)
	}
	if _, err := m.Submit(Meta{Copies: -1}, bytes.NewReader(samplePDF)); !errors.Is(err, ErrBadRequest) {
		t.Fatalf("negative copies error = %v", err)
	}

	job, err := m.Submit(Meta{Copies: 0}, bytes.NewReader(samplePDF))
	if err != nil {
		t.Fatalf("copies=0 should default to 1: %v", err)
	}
	if job.Copies != 1 || job.Title != "DocStudio print job" || job.FileName != pdfFileName {
		t.Fatalf("defaults = %+v", job)
	}

	store.maxBytes = 16
	if _, err := m.Submit(Meta{}, bytes.NewReader(samplePDF)); !errors.Is(err, ErrTooLarge) {
		t.Fatalf("oversize error = %v", err)
	}
	// Failed uploads must not leave jobs behind or half-written folders.
	if jobs := store.List(); len(jobs) != 1 {
		t.Fatalf("store should contain only the successful job: %+v", jobs)
	}
	entries, _ := os.ReadDir(store.Dir())
	for _, e := range entries {
		if strings.HasPrefix(e.Name(), ".incoming-") {
			t.Fatalf("temporary folder left behind: %s", e.Name())
		}
	}
}

func TestProcessPrintsAndRecordsOutcome(t *testing.T) {
	var got printer.Request
	calls := 0
	backend := &funcBackend{printFn: func(ctx context.Context, req printer.Request) error {
		calls++
		got = req
		return nil
	}}
	m, store := newTestManager(t, backend)
	job, err := m.Submit(Meta{Title: "Doc", Printer: "HP", Paper: "A4", Copies: 2, Duplex: true, Color: true}, bytes.NewReader(samplePDF))
	if err != nil {
		t.Fatalf("Submit: %v", err)
	}
	m.process(context.Background(), job.ID)
	if calls != 1 {
		t.Fatalf("backend called %d times", calls)
	}
	if got.JobID != job.ID || got.Title != "Doc" || got.Printer != "HP" || got.Paper != "A4" || got.Copies != 2 || !got.Duplex || !got.Color {
		t.Fatalf("print request = %+v", got)
	}
	if data, err := os.ReadFile(got.FilePath); err != nil || !bytes.Equal(data, samplePDF) {
		t.Fatalf("job file passed to backend missing: %v", err)
	}
	done, _ := store.Get(job.ID)
	if done.Status != StatusDone || done.Error != "" {
		t.Fatalf("job after print = %+v", done)
	}

	// A failed print is recorded with the backend error message.
	failing := &funcBackend{printFn: func(ctx context.Context, req printer.Request) error { return errors.New("printer offline") }}
	m2, store2 := newTestManager(t, failing)
	job2, _ := m2.Submit(Meta{}, bytes.NewReader(samplePDF))
	m2.process(context.Background(), job2.ID)
	failed, _ := store2.Get(job2.ID)
	if failed.Status != StatusFailed || !strings.Contains(failed.Error, "printer offline") {
		t.Fatalf("failed job = %+v", failed)
	}

	// Processing a job that is not queued does nothing.
	m2.process(context.Background(), job2.ID)
	again, _ := store2.Get(job2.ID)
	if again.UpdatedAt != failed.UpdatedAt {
		t.Fatal("non-queued job was processed again")
	}
}

func TestProcessMarksShutdownAsFailed(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	backend := &funcBackend{printFn: func(c context.Context, req printer.Request) error {
		cancel()
		return c.Err()
	}}
	m, store := newTestManager(t, backend)
	job, _ := m.Submit(Meta{}, bytes.NewReader(samplePDF))
	m.process(ctx, job.ID)
	got, _ := store.Get(job.ID)
	if got.Status != StatusFailed || !strings.Contains(got.Error, "stopped") {
		t.Fatalf("job = %+v", got)
	}
}

func TestSubmitQueueFull(t *testing.T) {
	m, store := newTestManager(t, nil)
	m.queue = make(chan string, 1)
	if _, err := m.Submit(Meta{Title: "first"}, bytes.NewReader(samplePDF)); err != nil {
		t.Fatalf("first submit: %v", err)
	}
	if _, err := m.Submit(Meta{Title: "second"}, bytes.NewReader(samplePDF)); !errors.Is(err, ErrQueueFull) {
		t.Fatalf("second submit error = %v", err)
	}
	jobs := store.List()
	if len(jobs) != 1 || jobs[0].Title != "first" {
		t.Fatalf("store = %+v", jobs)
	}
}

func TestDeleteRules(t *testing.T) {
	m, store := newTestManager(t, nil)
	first, _ := m.Submit(Meta{Title: "printing"}, bytes.NewReader(samplePDF))
	second, _ := m.Submit(Meta{Title: "queued"}, bytes.NewReader(samplePDF))
	if _, ok, err := store.Transition(first.ID, StatusQueued, StatusPrinting, ""); !ok || err != nil {
		t.Fatalf("transition: %v %v", ok, err)
	}
	if _, found, conflict := m.Delete(first.ID); !found || !conflict {
		t.Fatalf("deleting a printing job: found=%v conflict=%v", found, conflict)
	}
	if _, ok := store.Get(first.ID); !ok {
		t.Fatal("printing job must not be deleted")
	}
	job, found, conflict := m.Delete(second.ID)
	if !found || conflict || job.ID != second.ID {
		t.Fatalf("delete queued: %+v found=%v conflict=%v", job, found, conflict)
	}
	if _, ok := store.Get(second.ID); ok {
		t.Fatal("deleted job is still in the store")
	}
	if _, err := os.Stat(filepath.Join(store.Dir(), second.ID)); !os.IsNotExist(err) {
		t.Fatalf("job folder still exists: %v", err)
	}
	if _, found, _ := m.Delete("does-not-exist"); found {
		t.Fatal("unknown job reported as found")
	}
}

func TestCleanupRemovesOnlyExpiredIdleJobs(t *testing.T) {
	m, store := newTestManager(t, nil)
	now := time.Date(2026, 1, 1, 10, 0, 0, 0, time.UTC)
	store.SetClock(func() time.Time { return now })
	oldA, _ := m.Submit(Meta{Title: "old A"}, bytes.NewReader(samplePDF))
	oldPrinting, _ := m.Submit(Meta{Title: "old printing"}, bytes.NewReader(samplePDF))
	if _, ok, err := store.Transition(oldPrinting.ID, StatusQueued, StatusPrinting, ""); !ok || err != nil {
		t.Fatal("transition failed")
	}
	now = now.Add(25 * time.Hour)
	fresh, _ := m.Submit(Meta{Title: "fresh"}, bytes.NewReader(samplePDF))
	removed := store.Cleanup(RetentionTTL)
	if removed != 1 {
		t.Fatalf("removed = %d, want 1", removed)
	}
	if _, ok := store.Get(oldA.ID); ok {
		t.Fatal("old job was not removed")
	}
	if _, err := os.Stat(filepath.Join(store.Dir(), oldA.ID)); !os.IsNotExist(err) {
		t.Fatalf("old job folder still on disk: %v", err)
	}
	if _, ok := store.Get(fresh.ID); !ok {
		t.Fatal("fresh job was removed")
	}
	if _, ok := store.Get(oldPrinting.ID); !ok {
		t.Fatal("printing job must not be removed by cleanup")
	}
}

func TestStoreReloadsAndMarksInterruptedJobsFailed(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "jobs")
	store, err := NewStore(dir)
	if err != nil {
		t.Fatal(err)
	}
	m := NewManager(store, printer.NewDryRun(), nil)
	queued, _ := m.Submit(Meta{Title: "queued"}, bytes.NewReader(samplePDF))
	done, _ := m.Submit(Meta{Title: "done"}, bytes.NewReader(samplePDF))
	_, _, _ = store.SetStatus(done.ID, StatusDone, "")

	reloaded, err := NewStore(dir)
	if err != nil {
		t.Fatalf("reload: %v", err)
	}
	list := reloaded.List()
	if len(list) != 2 {
		t.Fatalf("reloaded jobs = %d", len(list))
	}
	gotQueued, _ := reloaded.Get(queued.ID)
	if gotQueued.Status != StatusFailed || !strings.Contains(gotQueued.Error, "restarted") {
		t.Fatalf("interrupted job = %+v", gotQueued)
	}
	gotDone, _ := reloaded.Get(done.ID)
	if gotDone.Status != StatusDone {
		t.Fatalf("done job changed: %+v", gotDone)
	}
}

func TestListSortsNewestFirst(t *testing.T) {
	m, store := newTestManager(t, nil)
	now := time.Date(2026, 1, 1, 10, 0, 0, 0, time.UTC)
	store.SetClock(func() time.Time { return now })
	first, _ := m.Submit(Meta{Title: "first"}, bytes.NewReader(samplePDF))
	now = now.Add(time.Minute)
	second, _ := m.Submit(Meta{Title: "second"}, bytes.NewReader(samplePDF))
	list := store.List()
	if len(list) != 2 || list[0].ID != second.ID || list[1].ID != first.ID {
		t.Fatalf("order = %+v", list)
	}
}
