package main

import (
	"bytes"
	"context"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"

	"docstudio.local/agent/internal/jobs"
	"docstudio.local/agent/internal/printer"
)

func TestSplitListTrimsAndSkipsEmpty(t *testing.T) {
	got := splitList(" C:\\Inbox , ,D:\\Print\\Inbox,  ")
	if len(got) != 2 || got[0] != `C:\Inbox` || got[1] != `D:\Print\Inbox` {
		t.Fatalf("splitList = %#v", got)
	}
	if empty := splitList("   "); len(empty) != 0 {
		t.Fatalf("splitList(blank) = %#v", empty)
	}
}

func TestParseFlagsRelayOptions(t *testing.T) {
	opts, set := parseFlags([]string{
		"-relay-url", "https://relay.example.com",
		"-relay-shop", "0123456789abcdef",
		"-relay-token", "secret-token",
	})
	for _, name := range []string{"relay-url", "relay-shop", "relay-token"} {
		if !set[name] {
			t.Fatalf("flag %q not marked as set", name)
		}
	}
	if opts.relayURL != "https://relay.example.com" || opts.relayShop != "0123456789abcdef" || opts.relayToken != "secret-token" {
		t.Fatalf("unexpected relay options: %+v", opts)
	}
	_, defaults := parseFlags(nil)
	for _, name := range []string{"relay-url", "relay-shop", "relay-token"} {
		if defaults[name] {
			t.Fatalf("flag %q unexpectedly set by default", name)
		}
	}
}

func TestLocalURLsAlwaysHasAtLeastOne(t *testing.T) {
	urls := localURLs(47820)
	if len(urls) == 0 {
		t.Fatal("no local URLs returned")
	}
	for _, u := range urls {
		if !strings.HasPrefix(u, "http://") || !strings.HasSuffix(u, ":47820") {
			t.Fatalf("unexpected URL %q", u)
		}
	}
}

type countingBackend struct {
	calls atomic.Int32
	infos []printer.Info
}

func (b *countingBackend) Name() string { return "counting" }
func (b *countingBackend) List(ctx context.Context) ([]printer.Info, error) {
	b.calls.Add(1)
	return b.infos, nil
}
func (b *countingBackend) Print(ctx context.Context, req printer.Request) error { return nil }

func TestPrinterCacheCachesNames(t *testing.T) {
	backend := &countingBackend{infos: []printer.Info{{Name: "HP LaserJet"}, {Name: "PDF"}}}
	cache := newPrinterCache(backend)
	first := cache.names(context.Background())
	second := cache.names(context.Background())
	if len(first) != 2 || first[0] != "HP LaserJet" || first[1] != "PDF" {
		t.Fatalf("names = %v", first)
	}
	if len(second) != 2 {
		t.Fatalf("second names = %v", second)
	}
	if backend.calls.Load() != 1 {
		t.Fatalf("backend.List called %d times, want 1", backend.calls.Load())
	}
	// The cache must hand out copies so callers cannot mutate cached state.
	first[0] = "mutated"
	if again := cache.names(context.Background()); again[0] != "HP LaserJet" {
		t.Fatalf("cached names mutated: %v", again)
	}
}

func TestMakeInboxHandlerQueuesPDFAndRejectsInvalid(t *testing.T) {
	store, err := jobs.NewStore(filepath.Join(t.TempDir(), "jobs"))
	if err != nil {
		t.Fatal(err)
	}
	manager := jobs.NewManager(store, printer.NewDryRun(), nil)
	handler := makeInboxHandler(manager, nil)

	bad := filepath.Join(t.TempDir(), "notes.pdf")
	if err := os.WriteFile(bad, []byte("not a pdf"), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := handler(context.Background(), bad, 9); err == nil {
		t.Fatal("invalid PDF should be rejected")
	}

	good := filepath.Join(t.TempDir(), "Passport sheet.pdf")
	pdf := []byte("%PDF-1.4\n1 0 obj\n<< /Type /Catalog >>\nendobj\n%%EOF\n")
	if err := os.WriteFile(good, pdf, 0o600); err != nil {
		t.Fatal(err)
	}
	if err := handler(context.Background(), good, int64(len(pdf))); err != nil {
		t.Fatalf("handler: %v", err)
	}
	list := store.List()
	if len(list) != 1 {
		t.Fatalf("jobs = %+v", list)
	}
	job := list[0]
	if job.Title != "Passport sheet" || job.Source != "usb" || job.FileName != "Passport sheet.pdf" || job.Status != jobs.StatusQueued {
		t.Fatalf("job = %+v", job)
	}
	if job.Bytes != int64(len(pdf)) {
		t.Fatalf("bytes = %d", job.Bytes)
	}
	path, _ := store.FilePath(job.ID)
	stored, _ := os.ReadFile(path)
	if !bytes.Equal(stored, pdf) {
		t.Fatal("stored PDF differs from inbox file")
	}
}
