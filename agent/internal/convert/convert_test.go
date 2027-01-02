package convert

import (
	"bytes"
	"context"
	"errors"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"testing"
)

func TestSupportedExt(t *testing.T) {
	for _, name := range []string{"a.doc", "a.docx", "a.odt", "a.rtf", "a.txt", "a.xls", "a.xlsx", "a.ods", "a.csv", "a.ppt", "a.pptx", "a.odp", "A.DOCX"} {
		if !SupportedExt(name) {
			t.Fatalf("expected supported: %s", name)
		}
	}
	for _, name := range []string{"a.pdf", "a.png", "a.exe", "", "noext"} {
		if SupportedExt(name) {
			t.Fatalf("expected unsupported: %s", name)
		}
	}
}

func TestConvertRejectsUnsupportedAndEmpty(t *testing.T) {
	c := NewOfficeConverter()
	c.LookPath = func(string) (string, error) { return "/bin/soffice", nil }
	c.Run = func(ctx context.Context, name string, args ...string) error { return nil }

	_, err := c.Convert(context.Background(), Request{FileName: "photo.png"}, bytes.NewReader([]byte("x")))
	if !errors.Is(err, ErrUnsupported) {
		t.Fatalf("expected ErrUnsupported, got %v", err)
	}

	_, err = c.Convert(context.Background(), Request{FileName: "doc.docx"}, bytes.NewReader(nil))
	if !errors.Is(err, ErrEmpty) {
		t.Fatalf("expected ErrEmpty, got %v", err)
	}
}

func TestConvertUnavailable(t *testing.T) {
	c := NewOfficeConverter()
	c.LookPath = func(string) (string, error) { return "", errors.New("missing") }
	_, err := c.Convert(context.Background(), Request{FileName: "doc.docx"}, bytes.NewReader([]byte("hello")))
	if !errors.Is(err, ErrUnavailable) {
		t.Fatalf("expected ErrUnavailable, got %v", err)
	}
}

func TestConvertTooLarge(t *testing.T) {
	c := NewOfficeConverter()
	c.MaxInputBytes = 4
	c.LookPath = func(string) (string, error) { return "/bin/soffice", nil }
	c.Run = func(ctx context.Context, name string, args ...string) error {
		t.Fatal("run should not be called")
		return nil
	}
	_, err := c.Convert(context.Background(), Request{FileName: "doc.docx"}, bytes.NewReader([]byte("12345")))
	if !errors.Is(err, ErrTooLarge) {
		t.Fatalf("expected ErrTooLarge, got %v", err)
	}
}

func TestConvertSuccess(t *testing.T) {
	c := NewOfficeConverter()
	c.LookPath = func(string) (string, error) { return "/bin/soffice", nil }
	var gotName string
	var gotArgs []string
	c.Run = func(ctx context.Context, name string, args ...string) error {
		gotName = name
		gotArgs = append([]string{}, args...)
		outDir := ""
		input := ""
		for i := 0; i < len(args); i++ {
			if args[i] == "--outdir" && i+1 < len(args) {
				outDir = args[i+1]
			}
			if strings.HasSuffix(args[i], ".docx") {
				input = args[i]
			}
		}
		if outDir == "" || input == "" {
			t.Fatalf("missing outdir/input in args: %v", args)
		}
		base := strings.TrimSuffix(filepath.Base(input), filepath.Ext(input))
		return os.WriteFile(filepath.Join(outDir, base+".pdf"), []byte("%PDF-1.4 converted"), 0o644)
	}

	res, err := c.Convert(context.Background(), Request{FileName: "My Report.DOCX"}, bytes.NewReader([]byte("hello")))
	if err != nil {
		t.Fatalf("Convert: %v", err)
	}
	if gotName != "/bin/soffice" {
		t.Fatalf("converter = %q", gotName)
	}
	joined := strings.Join(gotArgs, " ")
	for _, want := range []string{"--headless", "--convert-to", "pdf", "--outdir"} {
		if !strings.Contains(joined, want) {
			t.Fatalf("args missing %q: %v", want, gotArgs)
		}
	}
	if res.FileName != "My Report.pdf" {
		t.Fatalf("file name = %q", res.FileName)
	}
	if string(res.PDF) != "%PDF-1.4 converted" {
		t.Fatalf("unexpected pdf: %q", string(res.PDF))
	}
}

func TestCommonSofficePaths(t *testing.T) {
	paths := commonSofficePaths()
	if len(paths) == 0 {
		t.Fatal("expected common paths")
	}
	if runtime.GOOS == "windows" {
		found := false
		for _, p := range paths {
			if strings.HasSuffix(strings.ToLower(p), `soffice.exe`) {
				found = true
			}
		}
		if !found {
			t.Fatalf("expected windows soffice.exe path: %v", paths)
		}
	}
}
