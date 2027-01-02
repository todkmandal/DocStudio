// Command docstudio-agent is the DocStudio PC agent. It runs on a print shop's
// Windows or Linux computer, discovers printers on that PC, accepts PDF print
// jobs from the DocStudio Android app over the local network, prints jobs sent
// through USB inbox folders, and deletes job files automatically after 24 hours.
package main

import (
	"bufio"
	"context"
	"errors"
	"flag"
	"fmt"
	"log"
	"net"
	"net/http"
	"os"
	"os/exec"
	"os/signal"
	"path/filepath"
	"runtime"
	"sort"
	"strings"
	"sync"
	"syscall"
	"time"

	"docstudio.local/agent/internal/config"
	"docstudio.local/agent/internal/convert"
	"docstudio.local/agent/internal/discovery"
	"docstudio.local/agent/internal/jobs"
	"docstudio.local/agent/internal/printer"
	"docstudio.local/agent/internal/relay"
	"docstudio.local/agent/internal/server"
	"docstudio.local/agent/internal/software"
	"docstudio.local/agent/internal/usbinbox"
	"docstudio.local/agent/internal/version"
)

type options struct {
	configPath     string
	dataDir        string
	port           int
	discoveryPort  int
	bind           string
	name           string
	token          string
	inbox          string
	sumatra        string
	ghostscript    string
	dryRun         bool
	showVersion    bool
	relayURL       string
	relayShop      string
	relayToken     string
	defaultPrinter string
	install        bool
}

func main() {
	if err := run(os.Args[1:]); err != nil {
		log.Printf("docstudio-agent: %v", err)
		// Double-clicked exe: keep the console open so the error is readable
		// instead of flashing and closing.
		if len(os.Args) == 1 {
			fmt.Print("\nKoi error aaya. Band karne ke liye Enter dabao...")
			_, _ = bufio.NewReader(os.Stdin).ReadString('\n')
		}
		os.Exit(1)
	}
}

func parseFlags(args []string) (options, map[string]bool) {
	var opts options
	defaultDir, err := config.DefaultDir()
	if err != nil || defaultDir == "" {
		defaultDir = "."
	}
	fs := flag.NewFlagSet("docstudio-agent", flag.ContinueOnError)
	fs.StringVar(&opts.configPath, "config", filepath.Join(defaultDir, "config.json"), "path to the agent config file")
	fs.StringVar(&opts.dataDir, "data", "", "directory for the print spool (default: <config dir>/data)")
	fs.IntVar(&opts.port, "port", 0, "HTTP API port (default 47820)")
	fs.IntVar(&opts.discoveryPort, "discovery-port", 0, "UDP discovery port (default 47821)")
	fs.StringVar(&opts.bind, "bind", "0.0.0.0", "address to bind the HTTP API to")
	fs.StringVar(&opts.name, "name", "", "agent name shown on phones")
	fs.StringVar(&opts.token, "token", "", "pairing token (default: stored in config)")
	fs.StringVar(&opts.inbox, "inbox", "", "comma-separated USB inbox directories (default: stored in config)")
	fs.StringVar(&opts.sumatra, "sumatra", "", "path to SumatraPDF.exe (Windows)")
	fs.StringVar(&opts.ghostscript, "ghostscript", "", "path to gswin64c.exe (Windows)")
	fs.BoolVar(&opts.dryRun, "dry-run", false, "log print jobs without sending them to a printer")
	fs.BoolVar(&opts.showVersion, "version", false, "print the version and exit")
	fs.StringVar(&opts.relayURL, "relay-url", "", "DocStudio relay base URL for QR/cloud print jobs (optional)")
	fs.StringVar(&opts.relayShop, "relay-shop", "", "relay shop id for QR/cloud print jobs (optional)")
	fs.StringVar(&opts.relayToken, "relay-token", "", "relay agent token for QR/cloud print jobs (optional)")
	fs.StringVar(&opts.defaultPrinter, "default-printer", "", "shop default printer for jobs without a printer (wired or Wi-Fi, optional)")
	fs.BoolVar(&opts.install, "install", false, "save the flags to config, enable auto-start at login, then exit")
	fs.SetOutput(os.Stderr)
	_ = fs.Parse(args)
	set := map[string]bool{}
	fs.Visit(func(f *flag.Flag) { set[f.Name] = true })
	return opts, set
}

func run(args []string) error {
	opts, set := parseFlags(args)
	if opts.showVersion {
		fmt.Printf("docstudio-agent %s (protocol %d)\n", version.Version, version.Protocol)
		return nil
	}
	logger := log.New(os.Stdout, "", log.LstdFlags)
	logf := logger.Printf
	cfg, err := config.Load(opts.configPath)
	if err != nil {
		return err
	}
	configChanged := false
	if set["port"] {
		cfg.Port = opts.port
		configChanged = true
	}
	if set["discovery-port"] {
		cfg.DiscoveryPort = opts.discoveryPort
		configChanged = true
	}
	if set["name"] {
		cfg.Name = opts.name
		configChanged = true
	}
	if set["token"] {
		cfg.Token = opts.token
		configChanged = true
	}
	if set["inbox"] {
		cfg.InboxDirs = splitList(opts.inbox)
		configChanged = true
	}
	if set["sumatra"] {
		cfg.SumatraPath = opts.sumatra
		configChanged = true
	}
	if set["ghostscript"] {
		cfg.Ghostscript = opts.ghostscript
		configChanged = true
	}
	if set["relay-url"] {
		cfg.RelayURL = opts.relayURL
		configChanged = true
	}
	if set["relay-shop"] {
		cfg.RelayShopID = opts.relayShop
		configChanged = true
	}
	if set["relay-token"] {
		cfg.RelayToken = opts.relayToken
		configChanged = true
	}
	if set["default-printer"] {
		cfg.DefaultPrinter = opts.defaultPrinter
		configChanged = true
	}
	cfg.Name = strings.TrimSpace(cfg.Name)
	cfg.Token = strings.TrimSpace(cfg.Token)
	cfg.RelayURL = strings.TrimRight(strings.TrimSpace(cfg.RelayURL), "/")
	cfg.RelayShopID = strings.TrimSpace(cfg.RelayShopID)
	cfg.RelayToken = strings.TrimSpace(cfg.RelayToken)
	cfg.DefaultPrinter = strings.TrimSpace(cfg.DefaultPrinter)
	// First-run / damaged config repair: double-clicking the exe should just
	// work, so fill in anything missing instead of failing with an error.
	if cfg.Name == "" {
		hostname, _ := os.Hostname()
		cfg.Name = hostname
		if cfg.Name == "" {
			cfg.Name = "DocStudio PC"
		}
		configChanged = true
	}
	if cfg.Token == "" {
		cfg.Token = config.NewToken()
		configChanged = true
		logf("Naya pairing token generate hua. Android app me ye token daalo.")
	}
	if cfg.Port < 1 || cfg.Port > 65535 {
		cfg.Port = config.DefaultPort
		configChanged = true
	}
	if cfg.DiscoveryPort < 1 || cfg.DiscoveryPort > 65535 {
		cfg.DiscoveryPort = config.DefaultDiscoveryPort
		configChanged = true
	}
	if cfg.Name == "" || cfg.Token == "" {
		return errors.New("invalid configuration: name and token must be valid")
	}
	var relayClient *relay.Client
	if cfg.RelayConfigured() {
		if cfg.RelayURL == "" || cfg.RelayShopID == "" || cfg.RelayToken == "" {
			return errors.New("invalid configuration: relay-url, relay-shop and relay-token must be set together")
		}
		relayClient, err = relay.New(relay.Options{
			BaseURL: cfg.RelayURL,
			ShopID:  cfg.RelayShopID,
			Token:   cfg.RelayToken,
			Logf:    logf,
		})
		if err != nil {
			return fmt.Errorf("invalid configuration: %w", err)
		}
	}
	if configChanged {
		if err := config.Save(opts.configPath, cfg); err != nil {
			return err
		}
	}
	if opts.install {
		result, err := software.New(opts.configPath).Install(cfg.DefaultPrinter)
		if err != nil {
			return fmt.Errorf("install auto-start: %w", err)
		}
		fmt.Printf("%s\n", result.Message)
		if result.AutostartPath != "" {
			fmt.Printf("Auto-start entry: %s\n", result.AutostartPath)
		}
		if cfg.DefaultPrinter != "" {
			fmt.Printf("Shop default printer: %s\n", cfg.DefaultPrinter)
		}
		return nil
	}

	dataDir := opts.dataDir
	if dataDir == "" {
		dataDir = filepath.Join(filepath.Dir(opts.configPath), "data")
	}
	store, err := jobs.NewStore(filepath.Join(dataDir, "jobs"))
	if err != nil {
		return err
	}
	var backend printer.Backend
	switch {
	case opts.dryRun:
		backend = printer.NewDryRun()
	case runtime.GOOS == "windows":
		backend = printer.NewWindows(printer.WindowsOptions{
			SumatraPath: cfg.SumatraPath,
			Ghostscript: cfg.Ghostscript,
		})
	default:
		backend = printer.NewLinux()
	}

	manager := jobs.NewManager(store, backend, logf)
	manager.SetDefaultPrinter(cfg.DefaultPrinter)

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()

	go manager.Run(ctx)
	go manager.RunCleanup(ctx, 10*time.Minute, jobs.RetentionTTL)
	if relayClient != nil {
		go relayClient.Run(ctx, manager)
	}

	cache := newPrinterCache(backend)
	info := func() discovery.Response {
		cctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
		defer cancel()
		return discovery.Response{
			Service:      "docstudio-agent",
			Protocol:     version.Protocol,
			Name:         cfg.Name,
			Version:      version.Version,
			Platform:     runtime.GOOS,
			Port:         cfg.Port,
			AuthRequired: true,
			Printers:     cache.names(cctx),
		}
	}
	responder, discErr := discovery.Listen(fmt.Sprintf("0.0.0.0:%d", cfg.DiscoveryPort), info, logf)
	if discErr != nil {
		logf("discovery disabled: %v", discErr)
	} else {
		defer func() { _ = responder.Close() }()
		go func() {
			if err := responder.Serve(ctx); err != nil {
				logf("discovery stopped: %v", err)
			}
		}()
	}

	converter := convert.NewOfficeConverter()
	var inbox server.InboxService
	if relayClient != nil {
		inbox = relayClient
	}
	api := server.New(server.Options{
		Token:           cfg.Token,
		Name:            cfg.Name,
		Platform:        runtime.GOOS,
		Version:         version.Version,
		Port:            cfg.Port,
		GhostscriptPath: cfg.Ghostscript,
		Manager:         manager,
		PrinterList: func(ctx context.Context) ([]printer.Info, error) {
			cctx, cancel := context.WithTimeout(ctx, 20*time.Second)
			defer cancel()
			return backend.List(cctx)
		},
		Converter:    converter,
		Inbox:        inbox,
		SavedPrinter: manager.DefaultPrinter,
		SetSavedPrinter: func(name string) error {
			manager.SetDefaultPrinter(name)
			cfg.DefaultPrinter = strings.TrimSpace(name)
			if err := config.Save(opts.configPath, cfg); err != nil {
				return err
			}
			logf("default printer: %q", cfg.DefaultPrinter)
			return nil
		},
		Software: software.New(opts.configPath),
	})
	httpServer := &http.Server{
		Addr:              fmt.Sprintf("%s:%d", opts.bind, cfg.Port),
		Handler:           api.Handler(),
		ReadHeaderTimeout: 10 * time.Second,
		IdleTimeout:       120 * time.Second,
	}
	httpErr := make(chan error, 1)
	go func() {
		if err := httpServer.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
			httpErr <- err
		}
	}()

	if err := os.MkdirAll(dataDir, 0o700); err != nil {
		return fmt.Errorf("create data directory: %w", err)
	}
	watcher := usbinbox.New(cfg.InboxDirs, 3*time.Second, makeInboxHandler(manager, logf), logf)
	if err := watcher.EnsureDirs(); err != nil {
		logf("usb inbox: %v", err)
	} else {
		go watcher.Run(ctx)
	}

	logf("DocStudio PC agent %s (%s/%s)", version.Version, runtime.GOOS, runtime.GOARCH)
	if opts.dryRun {
		logf("mode: dry run — jobs are not sent to a physical printer")
	}
	logf("agent name: %s", cfg.Name)
	logf("pairing token: %s", cfg.Token)
	if relayClient != nil {
		logf("relay: %s shop %s (outbound polling every %s, token hidden)", relayClient.BaseURL(), relayClient.ShopID(), relayClient.PollInterval())
	} else {
		logf("relay: not configured (LAN + USB inbox only)")
	}
	if converter.Available() {
		logf("office conversion: enabled (LibreOffice/soffice detected)")
	} else {
		logf("office conversion: unavailable (install LibreOffice for Office-to-PDF)")
	}
	for _, u := range localURLs(cfg.Port) {
		logf("API: %s", u)
		logf("Editor (is PC par editing): %s/editor", u)
	}
	if responder != nil {
		logf("UDP discovery port: %d", cfg.DiscoveryPort)
	}
	for _, dir := range watcher.Dirs() {
		logf("USB inbox: %s", dir)
	}
	logf("spool: %s (jobs are deleted automatically after 24h)", store.Dir())
	logf("Band karne ke liye is window me Ctrl+C dabao (ya window close karo).")
	if len(os.Args) == 1 && runtime.GOOS == "windows" {
		// Double-click start: open the built-in PC editor in the browser so
		// shop staff can see that the agent is running.
		go func() {
			time.Sleep(1200 * time.Millisecond)
			_ = exec.Command("rundll32", "url.dll,FileProtocolHandler", fmt.Sprintf("http://127.0.0.1:%d/editor", cfg.Port)).Start()
		}()
	}
	go func() {
		cctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
		defer cancel()
		list, err := backend.List(cctx)
		if err != nil {
			logf("printer detection failed: %v", err)
			return
		}
		names := make([]string, 0, len(list))
		for _, p := range list {
			label := p.Name
			if p.IsDefault {
				label += " (default)"
			}
			names = append(names, label)
		}
		if len(names) == 0 {
			logf("printers: none found")
		} else {
			logf("printers: %s", strings.Join(names, ", "))
		}
	}()

	select {
	case <-ctx.Done():
		logf("shutting down")
	case err := <-httpErr:
		stop()
		if strings.Contains(err.Error(), "address already in use") {
			logf("Port %d pehle se istemal ho raha hai — agent shayad pehle se chal raha hai. Dusri agent window band karke dobara chalao, ya http://127.0.0.1:%d/editor kholo.", cfg.Port, cfg.Port)
			return nil
		}
		return fmt.Errorf("HTTP server: %w", err)
	}
	shutdownCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	_ = httpServer.Shutdown(shutdownCtx)
	return nil
}

func makeInboxHandler(manager *jobs.Manager, logf func(string, ...any)) usbinbox.Handler {
	if logf == nil {
		logf = func(string, ...any) {}
	}
	return func(ctx context.Context, path string, size int64) error {
		if err := ctx.Err(); err != nil {
			return err
		}
		f, err := os.Open(path)
		if err != nil {
			return err
		}
		defer f.Close()
		base := filepath.Base(path)
		job, err := manager.Submit(jobs.Meta{
			Title:    strings.TrimSuffix(base, filepath.Ext(base)),
			Copies:   1,
			Color:    true,
			Source:   "usb",
			FileName: base,
		}, f)
		if err != nil {
			return err
		}
		logf("usb inbox: queued %s as job %s (%d bytes)", base, job.ID, size)
		return nil
	}
}

func splitList(value string) []string {
	parts := strings.Split(value, ",")
	out := make([]string, 0, len(parts))
	for _, p := range parts {
		if trimmed := strings.TrimSpace(p); trimmed != "" {
			out = append(out, trimmed)
		}
	}
	return out
}

func lanScore(url string) int {
	switch {
	case strings.HasPrefix(url, "http://192.168."):
		return 0
	case strings.HasPrefix(url, "http://10."):
		return 1
	case strings.HasPrefix(url, "http://172."):
		return 2
	case strings.HasPrefix(url, "http://127."):
		return 3
	default:
		return 4
	}
}

func localURLs(port int) []string {
	urls := make([]string, 0, 4)
	addrs, err := net.InterfaceAddrs()
	if err == nil {
		for _, addr := range addrs {
			ipNet, ok := addr.(*net.IPNet)
			if !ok || ipNet.IP.IsLoopback() {
				continue
			}
			v4 := ipNet.IP.To4()
			if v4 == nil || v4.IsLinkLocalUnicast() {
				// Skip 169.254.x.x link-local leftovers from disconnected/virtual adapters.
				continue
			}
			urls = append(urls, fmt.Sprintf("http://%s:%d", v4.String(), port))
		}
	}
	sort.Slice(urls, func(i, j int) bool { return lanScore(urls[i]) < lanScore(urls[j]) })
	if len(urls) == 0 {
		urls = append(urls, fmt.Sprintf("http://127.0.0.1:%d", port))
	}
	return urls
}

// printerCache avoids running a slow PowerShell/lpstat query on every UDP
// discovery probe.
type printerCache struct {
	backend printer.Backend
	mu      sync.Mutex
	expires time.Time
	cached  []string
	ttl     time.Duration
}

func newPrinterCache(backend printer.Backend) *printerCache {
	return &printerCache{backend: backend, ttl: 15 * time.Second}
}

func (c *printerCache) names(ctx context.Context) []string {
	c.mu.Lock()
	if time.Now().Before(c.expires) {
		out := append([]string(nil), c.cached...)
		c.mu.Unlock()
		return out
	}
	c.mu.Unlock()
	list, err := c.backend.List(ctx)
	names := make([]string, 0, len(list))
	if err == nil {
		for _, p := range list {
			names = append(names, p.Name)
		}
	}
	c.mu.Lock()
	c.cached = names
	c.expires = time.Now().Add(c.ttl)
	c.mu.Unlock()
	return append([]string(nil), names...)
}
