# Verified invitation links

New invitations use `https://harrisonng.dev/peer-photos/join/#invite=…`. The capability stays in the fragment. The host does not receive it in HTTP requests. The landing page sends browsers to the existing PeerPhotos web library, on its original origin.

Publish the contents of `invite/host/` at the root of `harrisonng.dev`, separately from the PeerPhotos project Pages site. The Android association uses the certificate from the published PeerPhotos APK. Additional distribution channels signed with a different certificate need their own verified fingerprint.

For iOS, substitute the signed app's Application Identifier Prefix (usually the Apple Developer Team ID) in `invite/apple-app-site-association.template.json`. Serve it at `https://harrisonng.dev/.well-known/apple-app-site-association` as JSON, without a redirect or filename extension. Enable Associated Domains on the Apple App ID and use a matching provisioning profile. Both platforms need the association files available when verifying the updated app.

Existing `peerphotos://join` links and links to the original GitHub Pages library still work. Automatic OS routing applies to the verified host; user link-opening preferences can override it.
