# Changelog

## 0.2.0

- Renamed the project, launcher, native UI, iOS scheme and invitation page to **PeerPhotos**.
- New `peerphotos://` album links; existing `gatherphotos://` links still open.
- Retained the installed application identity and local storage paths for updating the earlier build.
- Added optional internet syncing through an authenticated secure-WebSocket relay, with end-to-end encrypted peer transfers and no server-side photo storage.
- Added per-album relay settings, invitation-carried connection details, waiting/cancel status and the Sync tab.
- Included a self-hostable relay, Docker/Caddy HTTPS deployment, bounds/timeouts and integration tests.

## 0.1.0

- Initial native Android/iOS implementation with local photo organization, shared album links and direct local-network synchronization.
