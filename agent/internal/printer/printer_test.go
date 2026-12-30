package printer

import (
	"context"
	"errors"
	"os"
	"os/exec"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
)

type recordedCall struct {
	name string
	args []string
}

func fakeRunner(calls *[]recordedCall, stdout string, err error) commandRunner {
	return func(ctx context.Context, name string, args ...string) ([]byte, error) {
		*calls = append(*calls, recordedCall{name: name, args: append([]string(nil), args...)})
		return []byte(stdout), err
	}
}

func TestLpArgsFullAndMinimal(t *testing.T) {
	got := LpArgs(Request{
		Printer:  " HP LaserJet ",
		Title:    "Passport sheet",
		FilePath: "/var/spool/job.pdf",
		Copies:   2,
		Duplex:   true,
		Paper:    "A4",
	})
	want := []string{
		"-d", "HP LaserJet",
		"-n", "2",
		"-t", "Passport sheet",
		"-o", "media=A4",
		"-o", "sides=two-sided-long-edge",
		"/var/spool/job.pdf",
	}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("LpArgs = %#v, want %#v", got, want)
	}

	minimal := LpArgs(Request{FilePath: "/tmp/a.pdf", Copies: 0})
	wantMinimal := []string{"-n", "1", "-o", "sides=one-sided", "/tmp/a.pdf"}
	if !reflect.DeepEqual(minimal, wantMinimal) {
		t.Fatalf("minimal LpArgs = %#v, want %#v", minimal, wantMinimal)
	}
}

func TestParseLpstatAndDefaultDestination(t *testing.T) {
	out := "HP_LaserJet accepting requests since Mon 01 Jan 2026 10:00:00 AM IST\n" +
		"PDF not accepting requests since Mon 01 Jan 2026 10:00:00 AM IST -\n" +
		"lpstat: No destinations added.\n"
	infos := ParseLpstat(out)
	if len(infos) != 2 {
		t.Fatalf("got %d printers: %+v", len(infos), infos)
	}
	if infos[0].Name != "HP_LaserJet" || infos[0].Status != "idle" {
		t.Fatalf("first printer = %+v", infos[0])
	}
	if infos[1].Name != "PDF" || infos[1].Status != "disabled" {
		t.Fatalf("second printer = %+v", infos[1])
	}
	if got := ParseLpstat("lpstat: No destinations added.\n"); len(got) != 0 {
		t.Fatalf("diagnostic line parsed as printer: %+v", got)
	}
	if got := ParseDefaultDestination("system default destination: HP_LaserJet\n"); got != "HP_LaserJet" {
		t.Fatalf("default = %q", got)
	}
	if got := ParseDefaultDestination("no system default destination\n"); got != "" {
		t.Fatalf("default = %q, want empty", got)
	}
}

func TestLinuxBackendListsAndPrints(t *testing.T) {
	var calls []recordedCall
	runner := func(ctx context.Context, name string, args ...string) ([]byte, error) {
		calls = append(calls, recordedCall{name: name, args: append([]string(nil), args...)})
		switch {
		case name == "lpstat" && len(args) == 1 && args[0] == "-a":
			return []byte("HP accepting requests since today\nOffice not accepting requests since today\n"), nil
		case name == "lpstat" && len(args) == 1 && args[0] == "-d":
			return []byte("system default destination: Office\n"), nil
		case name == "lp":
			return []byte("request id is HP-42 (1 file(s))\n"), nil
		default:
			return nil, errors.New("unexpected command")
		}
	}
	backend := NewLinuxWithOptions(LinuxOptions{LpPath: "lp", LpstatPath: "lpstat", Runner: runner})
	if backend.Name() != "cups" {
		t.Fatalf("Name = %q", backend.Name())
	}
	list, err := backend.List(context.Background())
	if err != nil {
		t.Fatalf("List: %v", err)
	}
	if len(list) != 2 || list[0].IsDefault || !list[1].IsDefault || list[1].Name != "Office" {
		t.Fatalf("unexpected printers: %+v", list)
	}
	req := Request{Printer: "HP", Title: "Doc", FilePath: "/spool/document.pdf", Copies: 1, Duplex: false, Paper: "A4"}
	if err := backend.Print(context.Background(), req); err != nil {
		t.Fatalf("Print: %v", err)
	}
	if len(calls) != 3 {
		t.Fatalf("expected 3 calls, got %d: %+v", len(calls), calls)
	}
	lpCall := calls[2]
	if lpCall.name != "lp" || !reflect.DeepEqual(lpCall.args, LpArgs(req)) {
		t.Fatalf("lp call = %+v", lpCall)
	}
}

func TestLinuxBackendReportsErrors(t *testing.T) {
	runner := func(ctx context.Context, name string, args ...string) ([]byte, error) {
		return nil, errors.New("lp: printer not found")
	}
	backend := NewLinuxWithOptions(LinuxOptions{LpPath: "lp", LpstatPath: "lpstat", Runner: runner})
	if _, err := backend.List(context.Background()); err == nil {
		t.Fatal("List should fail")
	}
	if err := backend.Print(context.Background(), Request{FilePath: "/x.pdf"}); err == nil {
		t.Fatal("Print should fail")
	}
}

func TestParseWindowsPrinters(t *testing.T) {
	single := `{"Name":"HP LaserJet","Default":true,"PrinterStatus":3,"DriverName":"HP Universal","PortName":"USB001"}`
	infos, err := ParseWindowsPrinters([]byte(single))
	if err != nil {
		t.Fatalf("single: %v", err)
	}
	if len(infos) != 1 {
		t.Fatalf("got %d", len(infos))
	}
	p := infos[0]
	if p.Name != "HP LaserJet" || !p.IsDefault || p.Status != "idle" || p.Driver != "HP Universal" || p.Port != "USB001" {
		t.Fatalf("printer = %+v", p)
	}

	array := `[{"Name":"PDF","Default":false,"PrinterStatus":7},{"Name":"  ","Default":false,"PrinterStatus":0},{"Name":"Office","Default":true,"PrinterStatus":4}]`
	infos, err = ParseWindowsPrinters([]byte(array))
	if err != nil {
		t.Fatalf("array: %v", err)
	}
	if len(infos) != 2 || infos[0].Name != "PDF" || infos[0].Status != "offline" || infos[1].Status != "printing" {
		t.Fatalf("array printers = %+v", infos)
	}

	if empties, err := ParseWindowsPrinters([]byte("  ")); err != nil || len(empties) != 0 {
		t.Fatalf("empty output: %v %+v", err, empties)
	}
	if _, err := ParseWindowsPrinters([]byte("not json")); err == nil {
		t.Fatal("expected a parse error")
	}
}

func TestWindowsStatusName(t *testing.T) {
	cases := map[int]string{0: "unknown", 3: "idle", 4: "printing", 7: "offline", 9: "error", 99: "unknown"}
	for code, want := range cases {
		if got := WindowsStatusName(code); got != want {
			t.Fatalf("WindowsStatusName(%d) = %q, want %q", code, got, want)
		}
	}
}

func TestWindowsBackendListsThroughPowerShell(t *testing.T) {
	var calls []recordedCall
	runner := fakeRunner(&calls, `[{"Name":"PDF","Default":false,"PrinterStatus":3},{"Name":"HP LaserJet","Default":true,"PrinterStatus":3}]`, nil)
	backend := NewWindows(WindowsOptions{Runner: runner, PowerShell: "powershell.exe", LookPath: func(string) (string, error) { return "", exec.ErrNotFound }})
	// Force a deterministic environment regardless of software installed on the test machine.
	backend.sumatra = ""
	backend.ghostscript = ""
	list, err := backend.List(context.Background())
	if err != nil {
		t.Fatalf("List: %v", err)
	}
	if len(list) != 2 || list[0].Name != "HP LaserJet" || !list[0].IsDefault || list[1].Name != "PDF" {
		t.Fatalf("printers = %+v", list)
	}
	if len(calls) != 1 || calls[0].name != "powershell.exe" {
		t.Fatalf("calls = %+v", calls)
	}
	if !strings.Contains(strings.Join(calls[0].args, " "), "Get-CimInstance Win32_Printer") {
		t.Fatalf("PowerShell command missing printer query: %v", calls[0].args)
	}
}

func TestWindowsPrintToolSelection(t *testing.T) {
	req := Request{Printer: "HP LaserJet", FilePath: `C:\spool\document.pdf`, Copies: 2, Duplex: true, Color: true, Paper: "A4"}

	var calls []recordedCall
	calls = nil
	w := NewWindows(WindowsOptions{Runner: fakeRunner(&calls, "", nil), LookPath: func(string) (string, error) { return "", exec.ErrNotFound }})
	w.sumatra = `C:\Tools\SumatraPDF.exe`
	w.ghostscript = `C:\Tools\gswin64c.exe`
	if err := w.Print(context.Background(), req); err != nil {
		t.Fatalf("Print: %v", err)
	}
	if len(calls) != 1 || calls[0].name != w.sumatra || !reflect.DeepEqual(calls[0].args, SumatraArgs(req)) {
		t.Fatalf("sumatra call = %+v", calls)
	}

	calls = nil
	w.sumatra = ""
	if err := w.Print(context.Background(), req); err != nil {
		t.Fatalf("Print via ghostscript: %v", err)
	}
	if len(calls) != 1 || calls[0].name != w.ghostscript || !reflect.DeepEqual(calls[0].args, GhostscriptArgs(req)) {
		t.Fatalf("ghostscript call = %+v", calls)
	}

	calls = nil
	w.ghostscript = ""
	if err := w.Print(context.Background(), req); err != nil {
		t.Fatalf("Print via fallback: %v", err)
	}
	if len(calls) != 1 || calls[0].name != "powershell.exe" {
		t.Fatalf("fallback call = %+v", calls)
	}
	script := strings.Join(calls[0].args, " ")
	if !strings.Contains(script, "-Verb PrintTo") || !strings.Contains(script, "-ArgumentList 'HP LaserJet'") {
		t.Fatalf("fallback script = %q", script)
	}
	if !strings.Contains(script, `'C:\spool\document.pdf'`) {
		t.Fatalf("fallback script missing quoted file: %q", script)
	}

	// No printer selected -> Print verb on the default printer.
	calls = nil
	if err := w.Print(context.Background(), Request{FilePath: `C:\spool\a.pdf`}); err != nil {
		t.Fatalf("Print default: %v", err)
	}
	script = strings.Join(calls[0].args, " ")
	if !strings.Contains(script, "-Verb Print ") || strings.Contains(script, "PrintTo") || strings.Contains(script, "-ArgumentList") {
		t.Fatalf("default fallback script = %q", script)
	}
}

func TestWindowsPrintPropagatesRunnerError(t *testing.T) {
	runner := func(ctx context.Context, name string, args ...string) ([]byte, error) {
		return nil, errors.New("access denied")
	}
	w := NewWindows(WindowsOptions{Runner: runner, PowerShell: "powershell.exe", LookPath: func(string) (string, error) { return "", exec.ErrNotFound }})
	w.sumatra = ""
	w.ghostscript = ""
	w.sumatra = `C:\SumatraPDF.exe`
	if err := w.Print(context.Background(), Request{FilePath: "x.pdf"}); err == nil || !strings.Contains(err.Error(), "access denied") {
		t.Fatalf("err = %v", err)
	}
}

func TestSumatraArgsAndSettings(t *testing.T) {
	req := Request{Printer: "HP LaserJet", FilePath: `C:\a.pdf`, Copies: 3, Duplex: false, Color: false, Paper: "A4"}
	got := SumatraArgs(req)
	want := []string{"-print-to", "HP LaserJet", "-print-settings", "3x, simplex, paper=A4, monochrome", "-silent", `C:\a.pdf`}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("SumatraArgs = %#v, want %#v", got, want)
	}
	if s := SumatraPrintSettings(Request{Copies: 1, Color: true}); s != "simplex, color" {
		t.Fatalf("settings = %q", s)
	}
	if s := SumatraPrintSettings(Request{Copies: 2, Duplex: true, Color: true, Paper: "Letter"}); s != "2x, duplexshort, paper=Letter, color" {
		t.Fatalf("settings = %q", s)
	}
	defaultPrinter := SumatraArgs(Request{FilePath: "a.pdf"})
	if defaultPrinter[0] != "-print-to-default" {
		t.Fatalf("default printer args = %#v", defaultPrinter)
	}
}

func TestGhostscriptArgs(t *testing.T) {
	got := GhostscriptArgs(Request{Printer: "HP LaserJet", FilePath: `C:\a.pdf`, Copies: 0})
	joined := strings.Join(got, "|")
	for _, want := range []string{"-sDEVICE=mswinpr2", "-dNumCopies=1", `-sOutputFile=%printer%HP LaserJet`, `C:\a.pdf`} {
		if !strings.Contains(joined, want) {
			t.Fatalf("GhostscriptArgs missing %q: %#v", want, got)
		}
	}
}

func TestWindowsFallbackEscapesQuotes(t *testing.T) {
	script := WindowsFallbackScript(Request{Printer: "Bob's Printer", FilePath: `C:\it's.pdf`})
	if !strings.Contains(script, `-ArgumentList 'Bob''s Printer'`) {
		t.Fatalf("printer not escaped: %q", script)
	}
	if !strings.Contains(script, `'C:\it''s.pdf'`) {
		t.Fatalf("file not escaped: %q", script)
	}
}

func TestDryRunBackend(t *testing.T) {
	d := NewDryRun()
	if d.Name() != "dry-run" {
		t.Fatalf("Name = %q", d.Name())
	}
	list, err := d.List(context.Background())
	if err != nil || len(list) != 1 || !list[0].IsDefault {
		t.Fatalf("List = %+v, %v", list, err)
	}
	missing := filepath.Join(t.TempDir(), "missing.pdf")
	if err := d.Print(context.Background(), Request{FilePath: missing}); err == nil {
		t.Fatal("Print should fail for a missing job file")
	}
	file := filepath.Join(t.TempDir(), "job.pdf")
	if err := os.WriteFile(file, []byte("%PDF-1.4\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	req := Request{JobID: "j1", FilePath: file, Printer: "PDF", Copies: 2}
	if err := d.Print(context.Background(), req); err != nil {
		t.Fatalf("Print: %v", err)
	}
	printed := d.Printed()
	if len(printed) != 1 || printed[0].JobID != "j1" || printed[0].Copies != 2 {
		t.Fatalf("Printed = %+v", printed)
	}
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if err := d.Print(ctx, req); err == nil {
		t.Fatal("Print should honor a cancelled context")
	}
}

func TestRunCommandCapturesStderr(t *testing.T) {
	if _, err := runCommand(context.Background(), "go", "definitely-not-a-command"); err == nil {
		t.Fatal("expected error")
	}
}
