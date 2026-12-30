package printer

import (
	"context"
	"os/exec"
	"strconv"
	"strings"
)

// Linux prints through CUPS using the standard `lp` / `lpstat` tools.
type Linux struct {
	run    commandRunner
	lp     string
	lpstat string
}

// LinuxOptions allows tests to inject command paths and a fake runner.
type LinuxOptions struct {
	LpPath     string
	LpstatPath string
	Runner     commandRunner
}

// NewLinux returns a CUPS backend using binaries found on PATH.
func NewLinux() *Linux {
	return NewLinuxWithOptions(LinuxOptions{})
}

// NewLinuxWithOptions builds a Linux backend with optional overrides.
func NewLinuxWithOptions(opts LinuxOptions) *Linux {
	l := &Linux{run: opts.Runner, lp: opts.LpPath, lpstat: opts.LpstatPath}
	if l.run == nil {
		l.run = runCommand
	}
	if l.lp == "" {
		l.lp = findExecutable("lp")
	}
	if l.lpstat == "" {
		l.lpstat = findExecutable("lpstat")
	}
	return l
}

func findExecutable(name string) string {
	if p, err := exec.LookPath(name); err == nil {
		return p
	}
	return name
}

func (l *Linux) Name() string { return "cups" }

func (l *Linux) List(ctx context.Context) ([]Info, error) {
	out, err := l.run(ctx, l.lpstat, "-a")
	if err != nil {
		return nil, err
	}
	infos := ParseLpstat(string(out))
	if len(infos) > 0 {
		if dOut, derr := l.run(ctx, l.lpstat, "-d"); derr == nil {
			if def := ParseDefaultDestination(string(dOut)); def != "" {
				for i := range infos {
					if infos[i].Name == def {
						infos[i].IsDefault = true
					}
				}
			}
		}
	}
	return infos, nil
}

func (l *Linux) Print(ctx context.Context, req Request) error {
	_, err := l.run(ctx, l.lp, LpArgs(req)...)
	return err
}

// ParseLpstat parses `lpstat -a` output into printer info entries.
func ParseLpstat(output string) []Info {
	infos := make([]Info, 0)
	seen := map[string]bool{}
	for _, line := range strings.Split(output, "\n") {
		line = strings.TrimSpace(line)
		if line == "" {
			continue
		}
		fields := strings.Fields(line)
		if len(fields) == 0 {
			continue
		}
		name := fields[0]
		// Skip diagnostics such as "lpstat: No destinations added."
		if strings.HasSuffix(name, ":") || strings.EqualFold(name, "lpstat") {
			continue
		}
		lower := strings.ToLower(line)
		if strings.Contains(lower, "no destinations added") {
			continue
		}
		if seen[name] {
			continue
		}
		seen[name] = true
		status := "unknown"
		switch {
		case strings.Contains(lower, "not accepting"):
			status = "disabled"
		case strings.Contains(lower, "accepting"):
			status = "idle"
		}
		infos = append(infos, Info{Name: name, Status: status})
	}
	return infos
}

// ParseDefaultDestination extracts the printer name from `lpstat -d` output.
func ParseDefaultDestination(output string) string {
	const marker = "system default destination:"
	for _, line := range strings.Split(output, "\n") {
		lower := strings.ToLower(line)
		idx := strings.Index(lower, marker)
		if idx < 0 {
			continue
		}
		name := strings.TrimSpace(line[idx+len(marker):])
		if name == "" || strings.HasPrefix(strings.ToLower(name), "none") {
			return ""
		}
		return name
	}
	return ""
}

// LpArgs builds the `lp` command arguments for req.
func LpArgs(req Request) []string {
	args := make([]string, 0, 12)
	if p := strings.TrimSpace(req.Printer); p != "" {
		args = append(args, "-d", p)
	}
	args = append(args, "-n", strconv.Itoa(NormalizeCopies(req.Copies)))
	if t := strings.TrimSpace(req.Title); t != "" {
		args = append(args, "-t", t)
	}
	if paper := strings.TrimSpace(req.Paper); paper != "" {
		args = append(args, "-o", "media="+paper)
	}
	if req.Duplex {
		args = append(args, "-o", "sides=two-sided-long-edge")
	} else {
		args = append(args, "-o", "sides=one-sided")
	}
	args = append(args, req.FilePath)
	return args
}
