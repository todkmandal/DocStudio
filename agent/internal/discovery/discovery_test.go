package discovery

import (
	"context"
	"encoding/json"
	"net"
	"testing"
	"time"
)

func sampleResponse() Response {
	return Response{
		Service:      "docstudio-agent",
		Protocol:     1,
		Name:         "Shop PC",
		Version:      "0.1.0",
		Platform:     "windows",
		Port:         47820,
		AuthRequired: true,
		Printers:     []string{"HP LaserJet", "PDF"},
	}
}

func TestHandleProbeAcceptsOnlyValidProbe(t *testing.T) {
	reply, ok := HandleProbe([]byte("DOCSTUDIO_DISCOVER_V1\n"), sampleResponse())
	if !ok {
		t.Fatal("valid probe was rejected")
	}
	var got Response
	if err := json.Unmarshal(reply, &got); err != nil {
		t.Fatalf("reply is not JSON: %v", err)
	}
	want := sampleResponse()
	if got.Name != want.Name || got.Port != want.Port || got.Protocol != want.Protocol || !got.AuthRequired {
		t.Fatalf("unexpected reply: %+v", got)
	}
	if len(got.Printers) != 2 || got.Printers[0] != "HP LaserJet" {
		t.Fatalf("printers = %v", got.Printers)
	}
	if _, ok := HandleProbe([]byte("HELLO"), want); ok {
		t.Fatal("invalid probe was accepted")
	}
	if _, ok := HandleProbe(nil, want); ok {
		t.Fatal("empty probe was accepted")
	}
}

func TestHandleProbeDefaultsServiceName(t *testing.T) {
	reply, ok := HandleProbe([]byte(Probe), Response{Name: "PC", Port: 1})
	if !ok {
		t.Fatal("probe rejected")
	}
	var got Response
	if err := json.Unmarshal(reply, &got); err != nil {
		t.Fatal(err)
	}
	if got.Service != "docstudio-agent" {
		t.Fatalf("service = %q", got.Service)
	}
}

func TestResponderAnswersUDPProbe(t *testing.T) {
	responder, err := Listen("127.0.0.1:0", sampleResponse, func(string, ...any) {})
	if err != nil {
		t.Fatalf("Listen: %v", err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	served := make(chan error, 1)
	go func() { served <- responder.Serve(ctx) }()

	conn, err := net.DialUDP("udp4", nil, responder.Addr().(*net.UDPAddr))
	if err != nil {
		t.Fatalf("DialUDP: %v", err)
	}
	defer conn.Close()
	if _, err := conn.Write([]byte(Probe)); err != nil {
		t.Fatalf("write probe: %v", err)
	}
	if err := conn.SetReadDeadline(time.Now().Add(3 * time.Second)); err != nil {
		t.Fatal(err)
	}
	buf := make([]byte, 2048)
	n, err := conn.Read(buf)
	if err != nil {
		t.Fatalf("read reply: %v", err)
	}
	var got Response
	if err := json.Unmarshal(buf[:n], &got); err != nil {
		t.Fatalf("reply JSON: %v", err)
	}
	if got.Name != "Shop PC" || got.Port != 47820 || got.Service != "docstudio-agent" {
		t.Fatalf("unexpected response: %+v", got)
	}

	cancel()
	_ = responder.Close()
	select {
	case err := <-served:
		if err != nil {
			t.Fatalf("Serve returned error after cancel: %v", err)
		}
	case <-time.After(3 * time.Second):
		t.Fatal("Serve did not stop after cancel")
	}
}

func TestListenRequiresInfoProvider(t *testing.T) {
	if _, err := Listen("127.0.0.1:0", nil, nil); err == nil {
		t.Fatal("expected error for nil info provider")
	}
}
