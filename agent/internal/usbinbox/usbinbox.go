// Package usbinbox watches one or more "USB inbox" folders for PDF files. A
// phone connected over USB (MTP/file transfer) can copy a PDF into the inbox;
// once the file size is stable the agent prints it and archives the file under
// <inbox>/printed/.
package usbinbox

import (
	"context"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

// Handler queues a stable PDF for printing. Returning an error keeps the file
// in the inbox for a later retry.
type Handler func(ctx context.Context, path string, size int64) error

// Watcher polls inbox directories on an interval.
type Watcher struct {
	dirs     []string
	interval time.Duration
	handler  Handler
	logf     func(string, ...any)
	mu       sync.Mutex
	seen     map[string]int64
}

// New builds a Watcher. interval defaults to 3 seconds.
func New(dirs []string, interval time.Duration, handler Handler, logf func(string, ...any)) *Watcher {
	if interval <= 0 {
		interval = 3 * time.Second
	}
	if logf == nil {
		logf = func(string, ...any) {}
	}
	cleaned := make([]string, 0, len(dirs))
	for _, d := range dirs {
		if s := strings.TrimSpace(d); s != "" {
			cleaned = append(cleaned, s)
		}
	}
	return &Watcher{dirs: cleaned, interval: interval, handler: handler, logf: logf, seen: map[string]int64{}}
}

// Dirs returns the watched directories.
func (w *Watcher) Dirs() []string { return append([]string(nil), w.dirs...) }

// EnsureDirs creates the inbox directories (and their printed/ subfolders).
func (w *Watcher) EnsureDirs() error {
	for _, dir := range w.dirs {
		if err := os.MkdirAll(dir, 0o755); err != nil {
			return fmt.Errorf("create inbox %s: %w", dir, err)
		}
	}
	return nil
}

// Run scans immediately and then on every tick until ctx is cancelled.
func (w *Watcher) Run(ctx context.Context) {
	ticker := time.NewTicker(w.interval)
	defer ticker.Stop()
	for {
		w.Scan(ctx)
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
		}
	}
}

// Scan performs one pass over all inbox directories and returns how many files
// were printed. A PDF is printed only after its size stayed unchanged between
// two consecutive passes, which avoids printing partially copied files.
func (w *Watcher) Scan(ctx context.Context) int {
	if w.handler == nil {
		return 0
	}
	w.mu.Lock()
	defer w.mu.Unlock()
	processed := 0
	alive := map[string]bool{}
	for _, dir := range w.dirs {
		entries, err := os.ReadDir(dir)
		if err != nil {
			if !os.IsNotExist(err) {
				w.logf("usb inbox %s: %v", dir, err)
			}
			continue
		}
		for _, entry := range entries {
			if entry.IsDir() {
				continue
			}
			name := entry.Name()
			if strings.HasPrefix(name, ".") || !strings.EqualFold(filepath.Ext(name), ".pdf") {
				continue
			}
			full := filepath.Join(dir, name)
			info, err := entry.Info()
			if err != nil || info.Size() <= 0 {
				continue
			}
			alive[full] = true
			size := info.Size()
			if prev, ok := w.seen[full]; !ok || prev != size {
				w.seen[full] = size
				continue
			}
			if ctx.Err() != nil {
				return processed
			}
			if err := w.handler(ctx, full, size); err != nil {
				w.logf("usb inbox: %s failed: %v", name, err)
				delete(w.seen, full)
				continue
			}
			if err := archiveFile(full); err != nil {
				w.logf("usb inbox: could not archive %s: %v", name, err)
			}
			delete(w.seen, full)
			processed++
		}
	}
	for path := range w.seen {
		if !alive[path] {
			delete(w.seen, path)
		}
	}
	return processed
}

// archiveFile moves a printed file into <dir>/printed/, avoiding overwrites.
func archiveFile(path string) error {
	dir := filepath.Dir(path)
	archiveDir := filepath.Join(dir, "printed")
	if err := os.MkdirAll(archiveDir, 0o755); err != nil {
		return err
	}
	base := filepath.Base(path)
	target := filepath.Join(archiveDir, base)
	if _, err := os.Stat(target); err == nil {
		ext := filepath.Ext(base)
		stem := strings.TrimSuffix(base, ext)
		target = filepath.Join(archiveDir, fmt.Sprintf("%s-%d%s", stem, time.Now().UnixNano(), ext))
	}
	return os.Rename(path, target)
}
