package server

import (
	"embed"
	"io/fs"
	"net/http"
)

// editorFiles holds the PC editor web UI served by the agent itself, so the
// shop computer gets the full editing suite from the same executable that
// accepts print jobs from the mobile app (no extra install, works offline
// on the shop LAN). The page is static; every API it calls (printers, jobs,
// inbox) stays behind the pairing token.
//
//go:embed editor
var editorFiles embed.FS

func (s *Server) handleEditorRoot(w http.ResponseWriter, r *http.Request) {
	http.Redirect(w, r, "/editor/", http.StatusFound)
}

func (s *Server) handleEditor(w http.ResponseWriter, r *http.Request) {
	sub, err := fs.Sub(editorFiles, "editor")
	if err != nil {
		http.Error(w, "editor unavailable", http.StatusInternalServerError)
		return
	}
	http.StripPrefix("/editor/", http.FileServer(http.FS(sub))).ServeHTTP(w, r)
}
