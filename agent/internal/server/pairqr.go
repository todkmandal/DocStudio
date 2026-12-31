package server

import (
	"fmt"
	"image"
	"image/color"
	"image/png"
	"net"
	"net/http"
	"net/url"
	"strconv"
	"strings"

	"rsc.io/qr"
)

// pairingHostPort resolves the LAN host used in the pairing payload from the
// request Host header (the address the operator actually opened the editor
// with), falling back to the configured agent port.
func (s *Server) pairingHostPort(r *http.Request) (string, int) {
	host := strings.TrimSpace(r.Host)
	port := s.port
	if h, p, err := net.SplitHostPort(host); err == nil {
		host = h
		if port == 0 {
			port, _ = strconv.Atoi(p)
		}
	}
	if port == 0 {
		port = 47820
	}
	return host, port
}

func (s *Server) pairingPayload(r *http.Request) string {
	host, port := s.pairingHostPort(r)
	q := url.Values{}
	q.Set("v", "1")
	q.Set("host", host)
	q.Set("port", strconv.Itoa(port))
	q.Set("token", s.token)
	q.Set("name", s.name)
	return "docstudio-agent://pair?" + q.Encode()
}

// handlePairingCode returns the pairing payload the PC editor shows as QR
// text; the token makes this endpoint useless to anyone who does not already
// know the pairing token.
func (s *Server) handlePairingCode(w http.ResponseWriter, r *http.Request) {
	host, port := s.pairingHostPort(r)
	writeJSON(w, http.StatusOK, map[string]any{
		"payload":   s.pairingPayload(r),
		"host":      host,
		"port":      port,
		"name":      s.name,
		"editorUrl": fmt.Sprintf("http://%s:%d/editor", host, port),
	})
}

// handlePairingQr renders the pairing payload as a QR PNG for the PC editor.
func (s *Server) handlePairingQr(w http.ResponseWriter, r *http.Request) {
	code, err := qr.Encode(s.pairingPayload(r), qr.M)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "pairing QR nahi ban paya: "+err.Error())
		return
	}
	w.Header().Set("Content-Type", "image/png")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(http.StatusOK)
	// code.Image() is one pixel per module; scale it up with a quiet zone so
	// phone cameras can read it off the PC screen reliably.
	img := code.Image()
	b := img.Bounds()
	const scale = 8
	const quiet = 4
	size := (b.Dx() + 2*quiet) * scale
	out := image.NewRGBA(image.Rect(0, 0, size, size))
	for y := 0; y < size; y++ {
		for x := 0; x < size; x++ {
			mx := x/scale - quiet
			my := y/scale - quiet
			if mx < 0 || my < 0 || mx >= b.Dx() || my >= b.Dy() {
				out.Set(x, y, color.White)
				continue
			}
			out.Set(x, y, img.At(b.Min.X+mx, b.Min.Y+my))
		}
	}
	_ = png.Encode(w, out)
}
