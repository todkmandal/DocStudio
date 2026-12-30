package usbinbox

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"testing"
	"time"
)

func writeFile(t *testing.T, path string, content []byte) {
	t.Helper()
	if err := os.WriteFile(path, content, 0o600); err != nil {
		t.Fatalf("write %s: %v", path, err)
	}
}

func TestScanWaitsForStableFileThenArchives(t *testing.T) {
	dir := t.TempDir()
	inbox := filepath.Join(dir, "Inbox")
	var handled []string
	w := New([]string{inbox}, time.Second, func(ctx context.Context, path string, size int64) error {
		handled = append(handled, path)
		if size != int64(len("hello pdf")) {
			t.Fatalf("size = %d", size)
		}
		return nil
	}, nil)
	if err := w.EnsureDirs(); err != nil {
		t.Fatal(err)
	}
	pdf := filepath.Join(inbox, "ticket.pdf")
	writeFile(t, pdf, []byte("hello pdf"))

	if n := w.Scan(context.Background()); n != 0 {
		t.Fatalf("first scan processed %d files before size was stable", n)
	}
	if len(handled) != 0 {
		t.Fatalf("handler called too early: %v", handled)
	}
	if n := w.Scan(context.Background()); n != 1 {
		t.Fatalf("second scan processed %d files, want 1", n)
	}
	if len(handled) != 1 || handled[0] != pdf {
		t.Fatalf("handled = %v", handled)
	}
	if _, err := os.Stat(pdf); !os.IsNotExist(err) {
		t.Fatalf("original file still in inbox: %v", err)
	}
	archived := filepath.Join(inbox, "printed", "ticket.pdf")
	if data, err := os.ReadFile(archived); err != nil || string(data) != "hello pdf" {
		t.Fatalf("archived file = %q, %v", data, err)
	}
	if n := w.Scan(context.Background()); n != 0 {
		t.Fatalf("archived file processed again: %d", n)
	}
}

func TestGrowingFileIsNotPrintedUntilStable(t *testing.T) {
	inbox := t.TempDir()
	calls := 0
	w := New([]string{inbox}, time.Second, func(ctx context.Context, path string, size int64) error {
		calls++
		return nil
	}, nil)
	pdf := filepath.Join(inbox, "scan.PDF")
	writeFile(t, pdf, []byte("%PD"))
	if n := w.Scan(context.Background()); n != 0 {
		t.Fatalf("scan 1 = %d", n)
	}
	writeFile(t, pdf, []byte("%PDF-1.4 partial"))
	if n := w.Scan(context.Background()); n != 0 {
		t.Fatalf("scan 2 = %d", n)
	}
	if calls != 0 {
		t.Fatalf("handler called %d times on a growing file", calls)
	}
	if n := w.Scan(context.Background()); n != 1 || calls != 1 {
		t.Fatalf("scan 3 = %d, calls = %d", n, calls)
	}
}

func TestHandlerFailureKeepsFileForRetry(t *testing.T) {
	inbox := t.TempDir()
	attempts := 0
	w := New([]string{inbox}, time.Second, func(ctx context.Context, path string, size int64) error {
		attempts++
		if attempts == 1 {
			return errors.New("queue full")
		}
		return nil
	}, nil)
	pdf := filepath.Join(inbox, "retry.pdf")
	writeFile(t, pdf, []byte("%PDF-1.4 retry"))
	w.Scan(context.Background()) // record size
	if n := w.Scan(context.Background()); n != 0 {
		t.Fatalf("failed handler should not count as processed, got %d", n)
	}
	if _, err := os.Stat(pdf); err != nil {
		t.Fatalf("file must stay in inbox after a failure: %v", err)
	}
	if attempts != 1 {
		t.Fatalf("attempts = %d", attempts)
	}
	w.Scan(context.Background()) // re-record size after failure
	if n := w.Scan(context.Background()); n != 1 || attempts != 2 {
		t.Fatalf("retry failed: n=%d attempts=%d", n, attempts)
	}
	if _, err := os.Stat(filepath.Join(inbox, "printed", "retry.pdf")); err != nil {
		t.Fatalf("file not archived after retry: %v", err)
	}
}

func TestScanSkipsNonPDFHiddenAndDirectories(t *testing.T) {
	inbox := t.TempDir()
	calls := 0
	w := New([]string{inbox}, time.Second, func(ctx context.Context, path string, size int64) error {
		calls++
		return nil
	}, nil)
	writeFile(t, filepath.Join(inbox, "notes.txt"), []byte("hello"))
	writeFile(t, filepath.Join(inbox, ".hidden.pdf"), []byte("%PDF-1.4 hidden"))
	writeFile(t, filepath.Join(inbox, "empty.pdf"), nil)
	if err := os.MkdirAll(filepath.Join(inbox, "folder.pdf"), 0o755); err != nil {
		t.Fatal(err)
	}
	for i := 0; i < 3; i++ {
		if n := w.Scan(context.Background()); n != 0 {
			t.Fatalf("scan %d processed %d unexpected files", i, n)
		}
	}
	if calls != 0 {
		t.Fatalf("handler called %d times", calls)
	}
	for _, name := range []string{"notes.txt", ".hidden.pdf", "empty.pdf"} {
		if _, err := os.Stat(filepath.Join(inbox, name)); err != nil {
			t.Fatalf("%s should be left untouched: %v", name, err)
		}
	}
}

func TestArchiveAvoidsOverwriting(t *testing.T) {
	inbox := t.TempDir()
	var sizes []int64
	w := New([]string{inbox}, time.Second, func(ctx context.Context, path string, size int64) error {
		sizes = append(sizes, size)
		return nil
	}, nil)
	pdf := filepath.Join(inbox, "doc.pdf")
	writeFile(t, pdf, []byte("%PDF-1.4 first"))
	w.Scan(context.Background())
	w.Scan(context.Background())

	writeFile(t, pdf, []byte("%PDF-1.4 second version"))
	w.Scan(context.Background())
	w.Scan(context.Background())

	if len(sizes) != 2 {
		t.Fatalf("processed %d files, want 2", len(sizes))
	}
	entries, err := os.ReadDir(filepath.Join(inbox, "printed"))
	if err != nil {
		t.Fatal(err)
	}
	if len(entries) != 2 {
		t.Fatalf("archived %d files, want 2: %v", len(entries), entries)
	}
	first, _ := os.ReadFile(filepath.Join(inbox, "printed", "doc.pdf"))
	if string(first) != "%PDF-1.4 first" {
		t.Fatalf("first archive overwritten: %q", first)
	}
}

func TestNewCleansDirsAndDefaults(t *testing.T) {
	w := New([]string{"  ", `C:\Inbox`, ""}, 0, nil, nil)
	dirs := w.Dirs()
	if len(dirs) != 1 || dirs[0] != `C:\Inbox` {
		t.Fatalf("dirs = %v", dirs)
	}
	if w.interval != 3*time.Second {
		t.Fatalf("interval = %v", w.interval)
	}
	if n := w.Scan(context.Background()); n != 0 {
		t.Fatalf("nil handler scan = %d", n)
	}
}
