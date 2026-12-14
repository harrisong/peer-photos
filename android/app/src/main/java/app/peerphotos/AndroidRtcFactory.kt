package app.peerphotos

import android.content.Context
import app.peerphotos.core.*
import org.webrtc.*
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class AndroidRtcFactory(context: Context) : RtcFactory {
    private val context = context.applicationContext
    companion object {
        private var initialized = false
        @Synchronized private fun initialize(context: Context) {
            if (!initialized) { PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions()); initialized = true }
        }
    }
    override fun create(servers: List<app.peerphotos.core.IceServer>, forceRelay: Boolean, initiator: Boolean, events: RtcEvents): RtcEndpoint {
        initialize(context)
        return Endpoint(servers, forceRelay, initiator, events)
    }
    private class Endpoint(servers: List<app.peerphotos.core.IceServer>, private val forceRelay: Boolean, initiator: Boolean, private val events: RtcEvents) : RtcEndpoint {
        private val factory = PeerConnectionFactory.builder().createPeerConnectionFactory()
        @Volatile private var channel: DataChannel? = null
        @Volatile private var closed = false
        private val ioLock = Any()
        private val peer: PeerConnection
        init {
            val configuration = PeerConnection.RTCConfiguration(servers.map { server -> PeerConnection.IceServer.builder(server.urls).setUsername(server.username ?: "").setPassword(server.credential ?: "").createIceServer() }).apply {
                sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                iceTransportsType = if (forceRelay) PeerConnection.IceTransportsType.RELAY else PeerConnection.IceTransportsType.ALL
            }
            peer = requireNotNull(factory.createPeerConnection(configuration, object : PeerConnection.Observer {
                override fun onSignalingChange(state: PeerConnection.SignalingState) {}
                override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) { if (state == PeerConnection.IceConnectionState.FAILED) events.ended("WebRTC ICE failed. Check TURN credentials and retry.") }
                override fun onConnectionChange(state: PeerConnection.PeerConnectionState) { if (!closed && state in listOf(PeerConnection.PeerConnectionState.FAILED, PeerConnection.PeerConnectionState.CLOSED)) events.ended("WebRTC peer disconnected") }
                override fun onIceConnectionReceivingChange(receiving: Boolean) {}
                override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {}
                override fun onIceCandidate(candidate: IceCandidate) { events.ice(RtcCandidate(candidate.sdp, candidate.sdpMid, candidate.sdpMLineIndex)) }
                override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}
                override fun onAddStream(stream: MediaStream) {}
                override fun onRemoveStream(stream: MediaStream) {}
                override fun onDataChannel(channel: DataChannel) { attach(channel) }
                override fun onRenegotiationNeeded() {}
            })) { "This device could not create a WebRTC connection" }
            if (initiator) attach(peer.createDataChannel("peerphotos-v1", DataChannel.Init().apply { ordered = true }))
        }
        private fun attach(value: DataChannel) {
            if (closed || channel != null || value.label() != "peerphotos-v1") { value.close(); value.dispose(); return }
            channel = value
            var reportedOpen = false
            fun state() {
                // SDK callbacks must not take the send/dispose lock: native
                // send can synchronously wait for this same signaling thread.
                if (closed) return
                if (value.state() == DataChannel.State.OPEN && !reportedOpen) {
                    reportedOpen = true
                    peer.getStats { report ->
                        val stats = report.statsMap
                        val selected = stats.values.firstNotNullOfOrNull { it.members["selectedCandidatePairId"] as? String }
                        val pair = selected?.let { stats[it] } ?: stats.values.firstOrNull { it.type == "candidate-pair" && it.members["state"] == "succeeded" && it.members["nominated"] == true }
                        val local = (pair?.members?.get("localCandidateId") as? String)?.let { stats[it] }
                        val remote = (pair?.members?.get("remoteCandidateId") as? String)?.let { stats[it] }
                        val relayed = local?.members?.get("candidateType") == "relay" || remote?.members?.get("candidateType") == "relay"
                        events.opened(if (relayed || forceRelay) "TURN relay" else if (pair != null) "Direct WebRTC" else "WebRTC")
                    }
                } else if (value.state() == DataChannel.State.CLOSED) events.ended("WebRTC data channel closed")
            }
            value.registerObserver(object : DataChannel.Observer {
                override fun onBufferedAmountChange(previousAmount: Long) {}
                override fun onStateChange() { state() }
                override fun onMessage(buffer: DataChannel.Buffer) {
                    val bytes = ByteArray(buffer.data.remaining()); buffer.data.get(bytes)
                    if (buffer.binary) events.bytes(bytes) else events.text(bytes.toString(Charsets.UTF_8))
                }
            })
            state()
        }
        private fun createDescription(offer: Boolean): String {
            val result = CompletableFuture<SessionDescription>()
            val observer = object : SdpObserver {
                override fun onCreateSuccess(value: SessionDescription) { result.complete(value) }
                override fun onCreateFailure(message: String) { result.completeExceptionally(IOException("Could not create WebRTC description")) }
                override fun onSetSuccess() {}
                override fun onSetFailure(message: String) {}
            }
            if (offer) peer.createOffer(observer, MediaConstraints()) else peer.createAnswer(observer, MediaConstraints())
            val description = result.get(15, TimeUnit.SECONDS)
            setDescription(description, true)
            return description.description
        }
        private fun setDescription(description: SessionDescription, local: Boolean) {
            val result = CompletableFuture<Unit>()
            val observer = object : SdpObserver {
                override fun onCreateSuccess(value: SessionDescription) {}
                override fun onCreateFailure(message: String) {}
                override fun onSetSuccess() { result.complete(Unit) }
                override fun onSetFailure(message: String) { result.completeExceptionally(IOException("Invalid WebRTC session description")) }
            }
            if (local) peer.setLocalDescription(observer, description) else peer.setRemoteDescription(observer, description)
            result.get(15, TimeUnit.SECONDS)
        }
        override fun offer() = createDescription(true)
        override fun answer() = createDescription(false)
        override fun remoteDescription(kind: String, sdp: String) = setDescription(SessionDescription(if (kind == "offer") SessionDescription.Type.OFFER else SessionDescription.Type.ANSWER, sdp), false)
        override fun candidate(value: RtcCandidate) { if (!peer.addIceCandidate(IceCandidate(value.sdpMid, value.sdpMLineIndex, value.candidate))) throw IOException("WebRTC rejected an ICE candidate") }
        override fun send(bytes: ByteArray) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
            while (true) {
                val sent = synchronized(ioLock) {
                    if (closed) throw IOException("WebRTC data channel is closed")
                    val current = channel ?: throw IOException("WebRTC is not connected")
                    if (current.state() != DataChannel.State.OPEN) throw IOException("WebRTC data channel is closed")
                    if (current.bufferedAmount() > 256 * 1024) false
                    else { if (!current.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), true))) throw IOException("WebRTC data channel is closed"); true }
                }
                if (sent) return
                if (System.nanoTime() > deadline) throw IOException("Peer stopped receiving WebRTC data")
                Thread.sleep(10)
            }
        }
        override fun text(value: String) { synchronized(ioLock) { if (!closed) channel?.send(DataChannel.Buffer(ByteBuffer.wrap(value.toByteArray(Charsets.UTF_8)), false)) } }
        override fun close() {
            val current = synchronized(ioLock) { if (closed) return; closed = true; channel.also { channel = null } }
            current?.unregisterObserver(); current?.close(); current?.dispose(); peer.close(); peer.dispose(); factory.dispose()
        }
    }
}
