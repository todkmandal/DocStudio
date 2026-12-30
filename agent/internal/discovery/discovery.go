// Package discovery implements LAN discovery of the PC agent. Phones send a
// fixed UDP probe to the broadcast address; the agent answers with a small
// JSON document describing where its HTTP API lives.
package discovery

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"strings"
)

// Probe is the UDP payload a phone broadcasts to find agents on the LAN.
const Probe = "DOCSTUDIO_DISCOVER_V1"

// Response is the JSON document returned to a valid probe.
type Response struct {
	Service      string   `json:"service"`
	Protocol     int      `json:"protocol"`
	Name         string   `json:"name"`
	Version      string   `json:"version"`
	Platform     string   `json:"platform"`
	Port         int      `json:"port"`
	AuthRequired bool     `json:"authRequired"`
	Printers     []string `json:"printers,omitempty"`
}

// HandleProbe returns the encoded response for payload when payload is a valid
// discovery probe, or ok=false for any other datagram.
func HandleProbe(payload []byte, info Response) (reply []byte, ok bool) {
	if strings.TrimSpace(string(payload)) != Probe {
		return nil, false
	}
	if info.Service == "" {
		info.Service = "docstudio-agent"
	}
	data, err := json.Marshal(info)
	if err != nil {
		return nil, false
	}
	return data, true
}

// Responder answers discovery probes on a UDP socket.
type Responder struct {
	conn *net.UDPConn
	info func() Response
	logf func(format string, args ...any)
}

// Listen binds a UDP socket on addr (for example "0.0.0.0:47821").
func Listen(addr string, info func() Response, logf func(string, ...any)) (*Responder, error) {
	if info == nil {
		return nil, errors.New("discovery: info provider is required")
	}
	if logf == nil {
		logf = func(string, ...any) {}
	}
	udpAddr, err := net.ResolveUDPAddr("udp4", addr)
	if err != nil {
		return nil, fmt.Errorf("resolve discovery address: %w", err)
	}
	conn, err := net.ListenUDP("udp4", udpAddr)
	if err != nil {
		return nil, fmt.Errorf("listen for discovery on %s: %w", addr, err)
	}
	return &Responder{conn: conn, info: info, logf: logf}, nil
}

// Serve answers probes until ctx is cancelled or the socket is closed.
func (r *Responder) Serve(ctx context.Context) error {
	done := make(chan struct{})
	defer close(done)
	go func() {
		select {
		case <-ctx.Done():
			_ = r.conn.Close()
		case <-done:
		}
	}()
	buf := make([]byte, 2048)
	for {
		n, remote, err := r.conn.ReadFromUDP(buf)
		if err != nil {
			if ctx.Err() != nil || errors.Is(err, net.ErrClosed) {
				return nil
			}
			return fmt.Errorf("read discovery probe: %w", err)
		}
		reply, ok := HandleProbe(buf[:n], r.info())
		if !ok || len(reply) == 0 {
			continue
		}
		if _, err := r.conn.WriteToUDP(reply, remote); err != nil {
			r.logf("discovery reply to %s failed: %v", remote, err)
		}
	}
}

// Close closes the UDP socket.
func (r *Responder) Close() error {
	return r.conn.Close()
}

// Addr returns the bound UDP address (useful in tests with port 0).
func (r *Responder) Addr() net.Addr {
	return r.conn.LocalAddr()
}
