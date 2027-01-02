// Package version holds build-independent identity constants for the agent.
package version

const (
	// Version is the agent semantic version reported on /ping and discovery.
	Version = "1.0.0"
	// Protocol is the wire protocol revision shared with the Android app.
	Protocol = 1
)
