// Package relay lets the PC agent receive print jobs from the DocStudio cloud
// relay. The agent only makes outbound HTTPS requests: it polls for queued
// jobs, claims one, downloads the PDF, prints it through the local job queue
// and reports the final status back to the relay.
package relay

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strings"
	"time"

	"docstudio.local/agent/internal/jobs"
	"docstudio.local/agent/internal/version"
)

const (
	// DefaultPollInterval is how often the agent asks the relay for new jobs.
	DefaultPollInterval = 3 * time.Second
	defaultHTTPTimeout  = 30 * time.Second
	maxReportedError    = 400
	maxJobsPerPoll      = 20
	maxUnreported       = 256
	defaultRetryDelay   = 400 * time.Millisecond
)

// Job is a relay print job as returned by the relay's agent API.
type Job struct {
	ID       string `json:"id"`
	Title    string `json:"title"`
	FileName string `json:"fileName"`
	Bytes    int64  `json:"bytes"`
	SHA256   string `json:"sha256"`
	Copies   int    `json:"copies"`
	Color    bool   `json:"color"`
	Duplex   bool   `json:"duplex"`
	Paper    string `json:"paper"`
	Status   string `json:"status"`
	Error    string `json:"error"`
	Source   string `json:"source"`
	Attempts int    `json:"attempts"`
}

// InboxItem is a Received-files inbox item as returned by the relay's agent
// API. Items are photos or PDFs uploaded by customers through the QR intake
// page and are deleted automatically after the retention window.
type InboxItem struct {
	ID          string `json:"id"`
	ShopID      string `json:"shopId"`
	Title       string `json:"title"`
	FileName    string `json:"fileName"`
	ContentType string `json:"contentType"`
	Kind        string `json:"kind"`
	Bytes       int64  `json:"bytes"`
	SHA256      string `json:"sha256"`
	Source      string `json:"source"`
	CreatedAt   int64  `json:"createdAt"`
	ExpiresAt   int64  `json:"expiresAt"`
}

// InboxFile is the downloaded original bytes of one Received file.
type InboxFile struct {
	Data        []byte
	ContentType string
	FileName    string
}

// StatusCode returns the HTTP status carried by a relay error, or 0 when the
// error did not come from a relay HTTP response.
func StatusCode(err error) int {
	var he *httpError
	if errors.As(err, &he) {
		return he.Status
	}
	return 0
}

// Options configures a relay Client.
type Options struct {
	// BaseURL is the public relay origin, e.g. https://relay.example.com.
	BaseURL string
	// ShopID and Token are issued by the relay's shop provisioning endpoint.
	ShopID string
	Token  string
	// PollInterval defaults to DefaultPollInterval.
	PollInterval time.Duration
	// HTTPClient defaults to a client with a 30 second timeout.
	HTTPClient *http.Client
	// Logf receives relay progress messages; nil discards them.
	Logf func(format string, args ...any)
}

// ErrConflict means the job was already claimed by another agent or is no
// longer queued.
var ErrConflict = errors.New("relay: job is not available")

type httpError struct {
	Status  int
	Message string
}

func (e *httpError) Error() string {
	if e.Message != "" {
		return fmt.Sprintf("relay HTTP %d: %s", e.Status, e.Message)
	}
	return fmt.Sprintf("relay HTTP %d", e.Status)
}

type outcome struct {
	status string
	errMsg string
}

// Client talks to one shop's agent API on the relay.
type Client struct {
	baseURL      string
	shopID       string
	token        string
	pollInterval time.Duration
	retryDelay   time.Duration
	http         *http.Client
	logf         func(string, ...any)

	// unreported remembers terminal outcomes that could not be delivered to
	// the relay yet, so a reclaimed job is reported instead of printed twice.
	// Only ProcessOnce mutates it.
	unreported map[string]outcome
}

// New validates opts and returns a relay client.
func New(opts Options) (*Client, error) {
	base := strings.TrimRight(strings.TrimSpace(opts.BaseURL), "/")
	if base == "" {
		return nil, errors.New("relay: base URL is required")
	}
	parsed, err := url.Parse(base)
	if err != nil || (parsed.Scheme != "http" && parsed.Scheme != "https") || parsed.Host == "" {
		return nil, fmt.Errorf("relay: invalid base URL %q", opts.BaseURL)
	}
	shopID := strings.TrimSpace(opts.ShopID)
	if shopID == "" {
		return nil, errors.New("relay: shop id is required")
	}
	token := strings.TrimSpace(opts.Token)
	if token == "" {
		return nil, errors.New("relay: agent token is required")
	}
	interval := opts.PollInterval
	if interval <= 0 {
		interval = DefaultPollInterval
	}
	httpClient := opts.HTTPClient
	if httpClient == nil {
		httpClient = &http.Client{Timeout: defaultHTTPTimeout}
	}
	logf := opts.Logf
	if logf == nil {
		logf = func(string, ...any) {}
	}
	return &Client{
		baseURL:      base,
		shopID:       shopID,
		token:        token,
		pollInterval: interval,
		retryDelay:   defaultRetryDelay,
		http:         httpClient,
		logf:         logf,
		unreported:   map[string]outcome{},
	}, nil
}

// BaseURL returns the normalised relay origin.
func (c *Client) BaseURL() string { return c.baseURL }

// ShopID returns the shop this client is paired with.
func (c *Client) ShopID() string { return c.shopID }

// PollInterval returns the configured poll interval.
func (c *Client) PollInterval() time.Duration { return c.pollInterval }

func (c *Client) jobURL(id, suffix string) string {
	return c.baseURL + "/api/v1/shops/" + url.PathEscape(c.shopID) + "/agent/jobs/" + url.PathEscape(id) + suffix
}

func (c *Client) do(ctx context.Context, method, target string, body []byte, contentType string) (*http.Response, error) {
	var reader io.Reader
	if body != nil {
		reader = bytes.NewReader(body)
	}
	req, err := http.NewRequestWithContext(ctx, method, target, reader)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Authorization", "Bearer "+c.token)
	req.Header.Set("Accept", "application/json")
	req.Header.Set("User-Agent", "docstudio-agent/"+version.Version)
	if contentType != "" {
		req.Header.Set("Content-Type", contentType)
	}
	return c.http.Do(req)
}

func responseError(resp *http.Response) error {
	message := ""
	data, _ := io.ReadAll(io.LimitReader(resp.Body, 4096))
	var body struct {
		Error string `json:"error"`
	}
	if json.Unmarshal(data, &body) == nil {
		message = strings.TrimSpace(body.Error)
	}
	return &httpError{Status: resp.StatusCode, Message: message}
}

func (c *Client) list(ctx context.Context) ([]Job, error) {
	target := c.baseURL + "/api/v1/shops/" + url.PathEscape(c.shopID) + "/agent/jobs"
	resp, err := c.do(ctx, http.MethodGet, target, nil, "")
	if err != nil {
		return nil, fmt.Errorf("relay: list jobs: %w", err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return nil, responseError(resp)
	}
	var payload struct {
		Jobs []Job `json:"jobs"`
	}
	if err := json.NewDecoder(io.LimitReader(resp.Body, 4<<20)).Decode(&payload); err != nil {
		return nil, fmt.Errorf("relay: decode job list: %w", err)
	}
	if len(payload.Jobs) > maxJobsPerPoll {
		payload.Jobs = payload.Jobs[:maxJobsPerPoll]
	}
	return payload.Jobs, nil
}

func (c *Client) claim(ctx context.Context, id string) (Job, error) {
	resp, err := c.do(ctx, http.MethodPost, c.jobURL(id, "/claim"), nil, "")
	if err != nil {
		return Job{}, fmt.Errorf("relay: claim job %s: %w", id, err)
	}
	defer resp.Body.Close()
	if resp.StatusCode == http.StatusConflict || resp.StatusCode == http.StatusNotFound {
		return Job{}, ErrConflict
	}
	if resp.StatusCode != http.StatusOK {
		return Job{}, responseError(resp)
	}
	var payload struct {
		Job Job `json:"job"`
	}
	if err := json.NewDecoder(io.LimitReader(resp.Body, 1<<20)).Decode(&payload); err != nil {
		return Job{}, fmt.Errorf("relay: decode claimed job %s: %w", id, err)
	}
	if payload.Job.ID == "" {
		payload.Job.ID = id
	}
	return payload.Job, nil
}

func (c *Client) download(ctx context.Context, id string) ([]byte, error) {
	resp, err := c.do(ctx, http.MethodGet, c.jobURL(id, "/file"), nil, "")
	if err != nil {
		return nil, fmt.Errorf("relay: download job %s: %w", id, err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return nil, responseError(resp)
	}
	data, err := io.ReadAll(io.LimitReader(resp.Body, jobs.MaxFileBytes+1))
	if err != nil {
		return nil, fmt.Errorf("relay: download job %s: %w", id, err)
	}
	if int64(len(data)) > jobs.MaxFileBytes {
		return nil, fmt.Errorf("relay: job %s is larger than the %d byte limit", id, jobs.MaxFileBytes)
	}
	return data, nil
}

func (c *Client) inboxURL(suffix string) string {
	return c.baseURL + "/api/v1/shops/" + url.PathEscape(c.shopID) + "/inbox" + suffix
}

// ListInbox lists the shop's Received files (QR intake inbox), newest first.
func (c *Client) ListInbox(ctx context.Context) ([]InboxItem, error) {
	resp, err := c.do(ctx, http.MethodGet, c.inboxURL(""), nil, "")
	if err != nil {
		return nil, fmt.Errorf("relay: list inbox: %w", err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return nil, responseError(resp)
	}
	var payload struct {
		Items []InboxItem `json:"items"`
	}
	if err := json.NewDecoder(io.LimitReader(resp.Body, 4<<20)).Decode(&payload); err != nil {
		return nil, fmt.Errorf("relay: decode inbox list: %w", err)
	}
	if payload.Items == nil {
		payload.Items = []InboxItem{}
	}
	return payload.Items, nil
}

// DownloadInbox downloads one Received file's original bytes.
func (c *Client) DownloadInbox(ctx context.Context, id string) (InboxFile, error) {
	resp, err := c.do(ctx, http.MethodGet, c.inboxURL("/"+url.PathEscape(id)+"/file"), nil, "")
	if err != nil {
		return InboxFile{}, fmt.Errorf("relay: download inbox item %s: %w", id, err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return InboxFile{}, responseError(resp)
	}
	data, err := io.ReadAll(io.LimitReader(resp.Body, jobs.MaxFileBytes+1))
	if err != nil {
		return InboxFile{}, fmt.Errorf("relay: download inbox item %s: %w", id, err)
	}
	if int64(len(data)) > jobs.MaxFileBytes {
		return InboxFile{}, fmt.Errorf("relay: inbox item %s is larger than the %d byte limit", id, jobs.MaxFileBytes)
	}
	fileName := ""
	if raw := resp.Header.Get("X-File-Name"); raw != "" {
		if decoded, derr := url.QueryUnescape(raw); derr == nil {
			fileName = decoded
		}
	}
	return InboxFile{Data: data, ContentType: resp.Header.Get("Content-Type"), FileName: fileName}, nil
}

// DeleteInbox removes one Received file from the relay.
func (c *Client) DeleteInbox(ctx context.Context, id string) error {
	resp, err := c.do(ctx, http.MethodDelete, c.inboxURL("/"+url.PathEscape(id)), nil, "")
	if err != nil {
		return fmt.Errorf("relay: delete inbox item %s: %w", id, err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return responseError(resp)
	}
	_, _ = io.Copy(io.Discard, io.LimitReader(resp.Body, 64<<10))
	return nil
}

func (c *Client) report(ctx context.Context, id, status, errMsg string) error {
	payload, err := json.Marshal(struct {
		Status string `json:"status"`
		Error  string `json:"error,omitempty"`
	}{Status: status, Error: truncateRunes(strings.TrimSpace(errMsg), maxReportedError)})
	if err != nil {
		return err
	}
	resp, err := c.do(ctx, http.MethodPost, c.jobURL(id, "/status"), payload, "application/json")
	if err != nil {
		return fmt.Errorf("relay: report job %s: %w", id, err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return responseError(resp)
	}
	_, _ = io.Copy(io.Discard, io.LimitReader(resp.Body, 64<<10))
	return nil
}

// reportWithRetry retries transient status-report failures a few times before
// giving up; the outcome is kept in memory so a later claim reports it again.
func (c *Client) reportWithRetry(ctx context.Context, id, status, errMsg string) error {
	delay := c.retryDelay
	if delay <= 0 {
		delay = defaultRetryDelay
	}
	var lastErr error
	for attempt := 0; attempt < 4; attempt++ {
		if attempt > 0 {
			timer := time.NewTimer(delay)
			select {
			case <-ctx.Done():
				timer.Stop()
				return ctx.Err()
			case <-timer.C:
			}
			delay *= 2
		}
		err := c.report(ctx, id, status, errMsg)
		if err == nil {
			return nil
		}
		lastErr = err
		var he *httpError
		if errors.As(err, &he) && he.Status < 500 && he.Status != http.StatusTooManyRequests {
			// 4xx responses (other than rate limiting) will not change on retry.
			return err
		}
	}
	return lastErr
}

// finish records the outcome, reports it to the relay and logs the result.
func (c *Client) finish(ctx context.Context, id, status, errMsg string) error {
	if len(c.unreported) >= maxUnreported {
		c.unreported = map[string]outcome{}
	}
	c.unreported[id] = outcome{status: status, errMsg: errMsg}
	if err := c.reportWithRetry(ctx, id, status, errMsg); err != nil {
		return fmt.Errorf("relay: job %s finished as %s but status was not delivered: %w", id, status, err)
	}
	delete(c.unreported, id)
	c.logf("relay: job %s reported %s", id, status)
	return nil
}

func (c *Client) handleClaimed(ctx context.Context, manager *jobs.Manager, claimed Job) error {
	// This agent already printed the job earlier but could not tell the relay.
	// Report the stored outcome instead of printing a second copy.
	if prior, ok := c.unreported[claimed.ID]; ok {
		if err := c.reportWithRetry(ctx, claimed.ID, prior.status, prior.errMsg); err != nil {
			return fmt.Errorf("relay: job %s status still not delivered: %w", claimed.ID, err)
		}
		delete(c.unreported, claimed.ID)
		c.logf("relay: job %s reported %s (recovered)", claimed.ID, prior.status)
		return nil
	}

	data, err := c.download(ctx, claimed.ID)
	if err != nil {
		var he *httpError
		if errors.As(err, &he) && (he.Status == http.StatusNotFound || he.Status == http.StatusConflict || he.Status == http.StatusGone) {
			return c.finish(ctx, claimed.ID, string(jobs.StatusFailed), "The print file is no longer available. Please upload it again.")
		}
		// Transient problem: leave the job to its lease so the relay requeues it.
		return err
	}
	if claimed.SHA256 != "" {
		sum := sha256.Sum256(data)
		if !strings.EqualFold(hex.EncodeToString(sum[:]), claimed.SHA256) {
			return c.finish(ctx, claimed.ID, string(jobs.StatusFailed), "The downloaded PDF failed its integrity check.")
		}
	}

	local, err := manager.Submit(jobs.Meta{
		Title:    firstNonEmpty(claimed.Title, "Relay print job"),
		Copies:   claimed.Copies,
		Duplex:   claimed.Duplex,
		Color:    claimed.Color,
		Paper:    claimed.Paper,
		Source:   "relay",
		FileName: firstNonEmpty(claimed.FileName, "document.pdf"),
	}, bytes.NewReader(data))
	if err != nil {
		message := "The shop PC could not accept this job."
		switch {
		case errors.Is(err, jobs.ErrInvalidPDF):
			message = "The file is not a valid PDF document."
		case errors.Is(err, jobs.ErrTooLarge):
			message = "The PDF is too large for the shop PC."
		}
		c.logf("relay: job %s rejected by local queue: %v", claimed.ID, err)
		return c.finish(ctx, claimed.ID, string(jobs.StatusFailed), message)
	}
	c.logf("relay: job %s (%q) queued as local job %s [copies=%d duplex=%v color=%v paper=%s]",
		claimed.ID, local.Title, local.ID, local.Copies, local.Duplex, local.Color, local.Paper)

	final, err := waitTerminal(ctx, manager.Store(), local.ID)
	if err != nil {
		return err
	}
	errMsg := ""
	if final.Status == jobs.StatusFailed {
		errMsg = firstNonEmpty(final.Error, "Printing failed on the shop PC.")
	}
	return c.finish(ctx, claimed.ID, string(final.Status), errMsg)
}

// ProcessOnce lists queued relay jobs and fully handles at most one of them:
// claim, download, print locally, wait for the result and report it back.
// handled is true when a job was claimed and processed.
func (c *Client) ProcessOnce(ctx context.Context, manager *jobs.Manager) (handled bool, err error) {
	listed, err := c.list(ctx)
	if err != nil {
		return false, err
	}
	for _, item := range listed {
		if err := ctx.Err(); err != nil {
			return false, err
		}
		claimed, err := c.claim(ctx, item.ID)
		if err != nil {
			if errors.Is(err, ErrConflict) {
				continue
			}
			return false, err
		}
		if err := c.handleClaimed(ctx, manager, claimed); err != nil {
			if ctx.Err() != nil {
				return true, ctx.Err()
			}
			return true, err
		}
		return true, nil
	}
	return false, nil
}

// Run polls the relay until ctx is cancelled. Consecutive identical errors are
// logged at most every 30 seconds so an offline shop does not flood its log.
func (c *Client) Run(ctx context.Context, manager *jobs.Manager) {
	timer := time.NewTimer(0)
	defer timer.Stop()
	var lastLog string
	var lastLogAt time.Time
	failing := false
	for {
		select {
		case <-ctx.Done():
			return
		case <-timer.C:
		}
		_, err := c.ProcessOnce(ctx, manager)
		if ctx.Err() != nil {
			return
		}
		if err != nil {
			now := time.Now()
			if msg := err.Error(); msg != lastLog || now.Sub(lastLogAt) >= 30*time.Second {
				c.logf("relay: %v (will retry)", err)
				lastLog = msg
				lastLogAt = now
			}
			failing = true
		} else if failing {
			c.logf("relay: connected to %s as shop %s", c.baseURL, c.shopID)
			failing = false
			lastLog = ""
		}
		timer.Reset(c.pollInterval)
	}
}

func waitTerminal(ctx context.Context, store *jobs.Store, id string) (jobs.Job, error) {
	ticker := time.NewTicker(100 * time.Millisecond)
	defer ticker.Stop()
	for {
		job, ok := store.Get(id)
		if !ok {
			return jobs.Job{}, fmt.Errorf("relay: local job %s disappeared before printing finished", id)
		}
		if job.Status != jobs.StatusQueued && job.Status != jobs.StatusPrinting {
			return job, nil
		}
		select {
		case <-ctx.Done():
			return jobs.Job{}, ctx.Err()
		case <-ticker.C:
		}
	}
}

func firstNonEmpty(values ...string) string {
	for _, value := range values {
		if trimmed := strings.TrimSpace(value); trimmed != "" {
			return trimmed
		}
	}
	return ""
}

func truncateRunes(value string, max int) string {
	runes := []rune(value)
	if len(runes) <= max {
		return value
	}
	return string(runes[:max])
}
