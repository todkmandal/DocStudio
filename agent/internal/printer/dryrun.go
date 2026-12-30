package printer

import (
	"context"
	"fmt"
	"os"
	"sync"
)

// DryRun is an in-memory backend used for tests and for `--dry-run`. It never
// talks to a real printer; Print only verifies that the job file exists.
type DryRun struct {
	mu       sync.Mutex
	printers []Info
	printed  []Request
}

// NewDryRun returns a DryRun backend with one fake printer.
func NewDryRun() *DryRun {
	return &DryRun{
		printers: []Info{{Name: "DocStudio PDF (dry run)", IsDefault: true, Status: "idle"}},
	}
}

func (d *DryRun) Name() string { return "dry-run" }

func (d *DryRun) List(ctx context.Context) ([]Info, error) {
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	d.mu.Lock()
	defer d.mu.Unlock()
	out := make([]Info, len(d.printers))
	copy(out, d.printers)
	return out, nil
}

func (d *DryRun) Print(ctx context.Context, req Request) error {
	if err := ctx.Err(); err != nil {
		return err
	}
	if _, err := os.Stat(req.FilePath); err != nil {
		return fmt.Errorf("job file is not readable: %w", err)
	}
	d.mu.Lock()
	d.printed = append(d.printed, req)
	d.mu.Unlock()
	return nil
}

// Printed returns a copy of all requests accepted by Print.
func (d *DryRun) Printed() []Request {
	d.mu.Lock()
	defer d.mu.Unlock()
	out := make([]Request, len(d.printed))
	copy(out, d.printed)
	return out
}
