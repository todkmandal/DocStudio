// Package jobs stores print jobs on disk (PDF + metadata) and processes them
// one at a time on a background worker. Jobs are removed automatically after
// the retention TTL (24 hours).
package jobs

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"

	"docstudio.local/agent/internal/printer"
)

// Status is the lifecycle state of a print job.
type Status string

const (
	StatusQueued    Status = "queued"
	StatusPrinting  Status = "printing"
	StatusDone      Status = "done"
	StatusFailed    Status = "failed"
	StatusCancelled Status = "cancelled"
)

var (
	// ErrInvalidPDF is returned when an upload does not start with %PDF-.
	ErrInvalidPDF = errors.New("file is not a PDF document")
	// ErrTooLarge is returned when an upload exceeds MaxFileBytes.
	ErrTooLarge = errors.New("file is larger than the 100 MB limit")
	// ErrNotFound is returned when a job does not exist.
	ErrNotFound = errors.New("job not found")
	// ErrConflict is returned when an operation is not allowed in the current state.
	ErrConflict = errors.New("job is currently printing")
	// ErrQueueFull is returned when the worker queue is full.
	ErrQueueFull = errors.New("print queue is full")
	// ErrBadRequest is returned for invalid job parameters.
	ErrBadRequest = errors.New("invalid print job")
)

const (
	// MaxFileBytes is the largest accepted PDF upload.
	MaxFileBytes int64 = 100 << 20
	// RetentionTTL is how long finished jobs are kept before cleanup.
	RetentionTTL = 24 * time.Hour

	metaFileName = "meta.json"
	pdfFileName  = "document.pdf"
)

// Job is the public representation of a print job.
type Job struct {
	ID        string    `json:"id"`
	Title     string    `json:"title"`
	Printer   string    `json:"printer,omitempty"`
	Copies    int       `json:"copies"`
	Duplex    bool      `json:"duplex"`
	Color     bool      `json:"color"`
	Paper     string    `json:"paper,omitempty"`
	Status    Status    `json:"status"`
	Error     string    `json:"error,omitempty"`
	Source    string    `json:"source,omitempty"`
	FileName  string    `json:"fileName,omitempty"`
	Bytes     int64     `json:"bytes"`
	CreatedAt time.Time `json:"createdAt"`
	UpdatedAt time.Time `json:"updatedAt"`
}

// Meta holds caller-supplied job parameters.
type Meta struct {
	Title    string
	Printer  string
	Paper    string
	Source   string
	FileName string
	Copies   int
	Duplex   bool
	Color    bool
}

// Store keeps jobs in memory and mirrors every job to <dir>/<id>/.
type Store struct {
	dir      string
	mu       sync.Mutex
	jobs     map[string]*Job
	now      func() time.Time
	maxBytes int64
}

// NewStore opens (or creates) the job store at dir and reloads existing jobs.
// Jobs that were queued or printing when the agent stopped are marked failed
// so a restart never prints the same document twice unexpectedly.
func NewStore(dir string) (*Store, error) {
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return nil, fmt.Errorf("create job store: %w", err)
	}
	s := &Store{dir: dir, jobs: map[string]*Job{}, now: time.Now, maxBytes: MaxFileBytes}
	entries, err := os.ReadDir(dir)
	if err != nil {
		return nil, fmt.Errorf("read job store: %w", err)
	}
	now := s.now()
	for _, entry := range entries {
		if !entry.IsDir() || strings.HasPrefix(entry.Name(), ".") {
			continue
		}
		data, err := os.ReadFile(filepath.Join(dir, entry.Name(), metaFileName))
		if err != nil {
			continue
		}
		var job Job
		if err := json.Unmarshal(data, &job); err != nil || job.ID != entry.Name() {
			continue
		}
		if job.Status == StatusQueued || job.Status == StatusPrinting {
			job.Status = StatusFailed
			job.Error = "agent restarted before the job finished"
			job.UpdatedAt = now
			_ = writeJobMeta(filepath.Join(dir, job.ID), job)
		}
		copyJob := job
		s.jobs[job.ID] = &copyJob
	}
	return s, nil
}

// SetClock overrides the store clock (tests only).
func (s *Store) SetClock(now func() time.Time) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if now != nil {
		s.now = now
	}
}

// Dir returns the directory that holds job folders.
func (s *Store) Dir() string { return s.dir }

// Create validates meta and r, writes the PDF and metadata to disk and records
// the job as queued. It does not start printing; use Manager.Submit for that.
func (s *Store) Create(meta Meta, r io.Reader) (Job, error) {
	if r == nil {
		return Job{}, fmt.Errorf("%w: empty request body", ErrBadRequest)
	}
	title := strings.TrimSpace(meta.Title)
	if title == "" {
		title = "DocStudio print job"
	}
	if runes := []rune(title); len(runes) > 120 {
		title = string(runes[:120])
	}
	copies := meta.Copies
	if copies == 0 {
		copies = 1
	}
	if copies < 1 || copies > 99 {
		return Job{}, fmt.Errorf("%w: copies must be between 1 and 99", ErrBadRequest)
	}
	id, err := newID()
	if err != nil {
		return Job{}, err
	}
	tempDir := filepath.Join(s.dir, ".incoming-"+id)
	if err := os.MkdirAll(tempDir, 0o700); err != nil {
		return Job{}, fmt.Errorf("create job directory: %w", err)
	}
	cleanup := true
	defer func() {
		if cleanup {
			_ = os.RemoveAll(tempDir)
		}
	}()
	pdfPath := filepath.Join(tempDir, pdfFileName)
	f, err := os.OpenFile(pdfPath, os.O_CREATE|os.O_WRONLY|os.O_EXCL, 0o600)
	if err != nil {
		return Job{}, fmt.Errorf("create job file: %w", err)
	}
	written, copyErr := io.Copy(f, io.LimitReader(r, s.maxBytes+1))
	closeErr := f.Close()
	if copyErr != nil {
		return Job{}, fmt.Errorf("store job file: %w", copyErr)
	}
	if closeErr != nil {
		return Job{}, fmt.Errorf("store job file: %w", closeErr)
	}
	if written > s.maxBytes {
		return Job{}, ErrTooLarge
	}
	if written == 0 {
		return Job{}, fmt.Errorf("%w: file is empty", ErrBadRequest)
	}
	if err := validatePDF(pdfPath); err != nil {
		return Job{}, err
	}
	now := s.now()
	fileName := strings.TrimSpace(meta.FileName)
	if fileName == "" {
		fileName = pdfFileName
	}
	job := Job{
		ID:        id,
		Title:     title,
		Printer:   strings.TrimSpace(meta.Printer),
		Copies:    copies,
		Duplex:    meta.Duplex,
		Color:     meta.Color,
		Paper:     strings.TrimSpace(meta.Paper),
		Status:    StatusQueued,
		Source:    strings.TrimSpace(meta.Source),
		FileName:  fileName,
		Bytes:     written,
		CreatedAt: now,
		UpdatedAt: now,
	}
	if job.Source == "" {
		job.Source = "api"
	}
	if err := writeJobMeta(tempDir, job); err != nil {
		return Job{}, err
	}
	if err := os.Rename(tempDir, filepath.Join(s.dir, id)); err != nil {
		return Job{}, fmt.Errorf("finalize job: %w", err)
	}
	cleanup = false
	s.mu.Lock()
	stored := job
	s.jobs[id] = &stored
	s.mu.Unlock()
	return job, nil
}

func validatePDF(path string) error {
	f, err := os.Open(path)
	if err != nil {
		return fmt.Errorf("read job file: %w", err)
	}
	defer f.Close()
	head := make([]byte, 5)
	if _, err := io.ReadFull(f, head); err != nil || string(head) != "%PDF-" {
		return ErrInvalidPDF
	}
	return nil
}

func writeJobMeta(dir string, job Job) error {
	data, err := json.MarshalIndent(job, "", "  ")
	if err != nil {
		return fmt.Errorf("encode job metadata: %w", err)
	}
	tmp := filepath.Join(dir, metaFileName+".tmp")
	if err := os.WriteFile(tmp, append(data, '\n'), 0o600); err != nil {
		return fmt.Errorf("write job metadata: %w", err)
	}
	if err := os.Rename(tmp, filepath.Join(dir, metaFileName)); err != nil {
		_ = os.Remove(tmp)
		return fmt.Errorf("save job metadata: %w", err)
	}
	return nil
}

func newID() (string, error) {
	buf := make([]byte, 8)
	if _, err := rand.Read(buf); err != nil {
		return "", fmt.Errorf("generate job id: %w", err)
	}
	return hex.EncodeToString(buf), nil
}

// Get returns a copy of the job with id.
func (s *Store) Get(id string) (Job, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	job, ok := s.jobs[id]
	if !ok {
		return Job{}, false
	}
	return *job, true
}

// List returns all jobs, newest first.
func (s *Store) List() []Job {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := make([]Job, 0, len(s.jobs))
	for _, job := range s.jobs {
		out = append(out, *job)
	}
	sort.Slice(out, func(i, j int) bool {
		if !out[i].CreatedAt.Equal(out[j].CreatedAt) {
			return out[i].CreatedAt.After(out[j].CreatedAt)
		}
		return out[i].ID > out[j].ID
	})
	return out
}

// FilePath returns the stored PDF path for a job.
func (s *Store) FilePath(id string) (string, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if _, ok := s.jobs[id]; !ok {
		return "", false
	}
	return filepath.Join(s.dir, id, pdfFileName), true
}

// SetStatus updates a job's status and persists the metadata.
func (s *Store) SetStatus(id string, status Status, errMsg string) (Job, bool, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	job, ok := s.jobs[id]
	if !ok {
		return Job{}, false, nil
	}
	updated := *job
	updated.Status = status
	updated.Error = errMsg
	updated.UpdatedAt = s.now()
	if err := writeJobMeta(filepath.Join(s.dir, id), updated); err != nil {
		return *job, true, err
	}
	*job = updated
	return updated, true, nil
}

// Transition moves a job from one status to another atomically. ok is false
// when the job does not exist or is not currently in the "from" status.
func (s *Store) Transition(id string, from Status, to Status, errMsg string) (job Job, ok bool, err error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	current, exists := s.jobs[id]
	if !exists || current.Status != from {
		return Job{}, false, nil
	}
	updated := *current
	updated.Status = to
	updated.Error = errMsg
	updated.UpdatedAt = s.now()
	if err := writeJobMeta(filepath.Join(s.dir, id), updated); err != nil {
		return *current, true, err
	}
	*current = updated
	return updated, true, nil
}

// Delete removes a queued or finished job and its files. A job that is
// currently printing is returned with deleted=false and left untouched.
func (s *Store) Delete(id string) (job Job, deleted bool) {
	s.mu.Lock()
	current, ok := s.jobs[id]
	if !ok {
		s.mu.Unlock()
		return Job{}, false
	}
	if current.Status == StatusPrinting {
		copyJob := *current
		s.mu.Unlock()
		return copyJob, false
	}
	delete(s.jobs, id)
	copyJob := *current
	s.mu.Unlock()
	_ = os.RemoveAll(filepath.Join(s.dir, id))
	return copyJob, true
}

// Cleanup removes jobs whose last update is older than ttl and returns how many
// were removed. Jobs that are printing are never removed.
func (s *Store) Cleanup(ttl time.Duration) int {
	s.mu.Lock()
	defer s.mu.Unlock()
	cutoff := s.now().Add(-ttl)
	removed := 0
	for id, job := range s.jobs {
		if job.Status == StatusPrinting {
			continue
		}
		if job.UpdatedAt.After(cutoff) {
			continue
		}
		delete(s.jobs, id)
		_ = os.RemoveAll(filepath.Join(s.dir, id))
		removed++
	}
	return removed
}

// Manager queues created jobs and prints them sequentially with a Backend.
type Manager struct {
	store   *Store
	backend printer.Backend
	queue   chan string
	logf    func(format string, args ...any)

	// defaultMu guards defaultPrinter, the shop's preferred printer (wired or
	// Wi-Fi) chosen from the app. Jobs that do not name a printer use it.
	defaultMu      sync.RWMutex
	defaultPrinter string
}

// NewManager wires a Store to a printer Backend.
func NewManager(store *Store, backend printer.Backend, logf func(string, ...any)) *Manager {
	if logf == nil {
		logf = func(string, ...any) {}
	}
	return &Manager{store: store, backend: backend, queue: make(chan string, 256), logf: logf}
}

// DefaultPrinter returns the saved shop default printer ("" uses the OS default).
func (m *Manager) DefaultPrinter() string {
	m.defaultMu.RLock()
	defer m.defaultMu.RUnlock()
	return m.defaultPrinter
}

// SetDefaultPrinter saves the shop default printer used for jobs without an
// explicit printer (including QR/relay jobs and the USB inbox).
func (m *Manager) SetDefaultPrinter(name string) {
	m.defaultMu.Lock()
	m.defaultPrinter = strings.TrimSpace(name)
	m.defaultMu.Unlock()
}

// Store returns the underlying job store.
func (m *Manager) Store() *Store { return m.store }

// Backend returns the underlying printer backend.
func (m *Manager) Backend() printer.Backend { return m.backend }

// Submit stores a new job and puts it on the print queue. When meta.Printer is
// blank the saved shop default printer is applied.
func (m *Manager) Submit(meta Meta, r io.Reader) (Job, error) {
	if strings.TrimSpace(meta.Printer) == "" {
		meta.Printer = m.DefaultPrinter()
	}
	job, err := m.store.Create(meta, r)
	if err != nil {
		return Job{}, err
	}
	select {
	case m.queue <- job.ID:
		return job, nil
	default:
		_, _ = m.store.Delete(job.ID)
		return Job{}, ErrQueueFull
	}
}

// Run processes queued jobs until ctx is cancelled.
func (m *Manager) Run(ctx context.Context) {
	for {
		select {
		case <-ctx.Done():
			return
		case id := <-m.queue:
			m.process(ctx, id)
		}
	}
}

// process prints one queued job and records the outcome.
func (m *Manager) process(ctx context.Context, id string) {
	job, ok, err := m.store.Transition(id, StatusQueued, StatusPrinting, "")
	if err != nil {
		m.logf("job %s: could not update status: %v", id, err)
		_, _, _ = m.store.SetStatus(id, StatusFailed, "could not update job metadata")
		return
	}
	if !ok {
		return
	}
	path, exists := m.store.FilePath(id)
	if !exists {
		_, _, _ = m.store.SetStatus(id, StatusFailed, "job file is missing")
		return
	}
	printerName := strings.TrimSpace(job.Printer)
	if printerName == "" {
		printerName = "default printer"
	}
	m.logf("printing job %s (%q) on %s [copies=%d duplex=%v color=%v paper=%s]",
		job.ID, job.Title, printerName, job.Copies, job.Duplex, job.Color, job.Paper)
	req := printer.Request{
		JobID:    job.ID,
		Title:    job.Title,
		Printer:  job.Printer,
		FilePath: path,
		Copies:   job.Copies,
		Duplex:   job.Duplex,
		Color:    job.Color,
		Paper:    job.Paper,
	}
	if err := m.backend.Print(ctx, req); err != nil {
		if ctx.Err() != nil {
			_, _, _ = m.store.SetStatus(id, StatusFailed, "agent stopped while printing")
			return
		}
		m.logf("job %s failed: %v", id, err)
		_, _, _ = m.store.SetStatus(id, StatusFailed, err.Error())
		return
	}
	_, _, _ = m.store.SetStatus(id, StatusDone, "")
	m.logf("job %s done", id)
}

// Delete removes a job unless it is printing. found is false when the job does
// not exist; conflict is true when the job exists but is printing right now.
func (m *Manager) Delete(id string) (job Job, found bool, conflict bool) {
	job, deleted := m.store.Delete(id)
	if deleted {
		return job, true, false
	}
	if job.ID != "" {
		return job, true, true
	}
	return Job{}, false, false
}

// RunCleanup removes expired jobs immediately and then every interval until
// ctx is cancelled.
func (m *Manager) RunCleanup(ctx context.Context, interval, ttl time.Duration) {
	if interval <= 0 {
		interval = 10 * time.Minute
	}
	if removed := m.store.Cleanup(ttl); removed > 0 {
		m.logf("cleanup removed %d expired job(s)", removed)
	}
	ticker := time.NewTicker(interval)
	defer ticker.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
			if removed := m.store.Cleanup(ttl); removed > 0 {
				m.logf("cleanup removed %d expired job(s)", removed)
			}
		}
	}
}
