package com.relaypony.desktop

import com.relaypony.crypto.AgeProvider
import com.relaypony.crypto.Identity
import com.relaypony.crypto.PqIdentity
import com.relaypony.crypto.PqPair
import com.relaypony.crypto.Recipient
import com.relaypony.session.HelloAuth
import com.relaypony.session.pairing.PqExchange
import com.relaypony.session.pairing.PqMode
import com.relaypony.session.pairing.TrustStore
import com.relaypony.transport.WireProtocol

/**
 * This computer's post-quantum side (PROTOCOL_v4), shared by the GUI and the command line so the
 * two can't apply the rules differently: the hybrid identity beside the age one, each paired
 * device's exchange state, what a LAN send to a device is encrypted to and tagged with, and
 * whether a HELLO's tag is good.
 *
 * The GUI passes a [send] that delivers key messages and drives the exchange. The command line
 * leaves it out: it reads the state the GUI built and never starts an exchange itself.
 */
internal class PqSupport(
    private val provider: AgeProvider,
    baseIdentity: Identity,
    identityStore: FileIdentityStore,
    trust: TrustStore,
    send: (peer: String, payload: ByteArray) -> Unit = { _, _ -> },
) {
    val pqIdentity: PqIdentity = identityStore.loadOrCreatePq()

    /** The age identity with the hybrid key attached: opens what was sealed to either key. */
    val identity: Identity = provider.withPq(baseIdentity, pqIdentity)

    val myHandle: String = String(provider.recipientToQr(provider.recipientOf(baseIdentity)), Charsets.UTF_8)
    private val myScalar: ByteArray = provider.scalarOf(baseIdentity)

    val peers = FilePqPeerStore()
    val exchange = PqExchange(provider, myScalar, myHandle, pqIdentity, trust, peers, send)

    /** What a LAN send to one device is encrypted to and tagged with. */
    class SendKeys(val recipient: Recipient, val helloAuth: (ByteArray) -> ByteArray)

    /** A send stopped because it would have had to go out on the 4.x forms when it must not. */
    class NotPostQuantumException(val pending: Boolean) : Exception(if (pending) "key exchange not finished" else "post-quantum required")

    /**
     * The keys for a LAN send to [peer] (PROTOCOL_v4 section 6). A post-quantum pair gets the
     * hybrid key and an RPH2 tag. A 4.x device gets the handle and RPH1, unless [requirePq]. A
     * device that has sent a hybrid key but whose exchange isn't finished is never sent to on the
     * 4.x forms: [onPending] may push the exchange along, it is given [waitMs], then the send
     * fails. Blocks, so call it off the event thread.
     */
    fun sendKeysFor(peer: String, requirePq: Boolean, waitMs: Long = 0, onPending: () -> Unit = {}): SendKeys {
        var mode = exchange.mode(peer)
        if (mode == PqMode.PENDING && waitMs > 0) {
            onPending()
            val deadline = System.currentTimeMillis() + waitMs
            while (mode == PqMode.PENDING && System.currentTimeMillis() < deadline) {
                Thread.sleep(150)
                mode = exchange.mode(peer)
            }
        }
        return when (mode) {
            PqMode.READY -> {
                val peerPq = exchange.peerPq(peer)
                val k5 = exchange.k5(peer, PqPair.HELLO_INFO)
                if (peerPq == null || k5 == null) throw NotPostQuantumException(pending = true)
                SendKeys(provider.pqRecipient(peerPq), HelloAuth.signerV2(k5))
            }
            PqMode.PENDING -> throw NotPostQuantumException(pending = true)
            PqMode.CLASSIC -> {
                if (requirePq) throw NotPostQuantumException(pending = false)
                SendKeys(
                    provider.recipientFromQr(peer.toByteArray(Charsets.UTF_8)),
                    HelloAuth.signer(myScalar, myHandle, peer),
                )
            }
        }
    }

    enum class TagVerdict { GOOD, BAD, NOT_POST_QUANTUM }

    /**
     * Whether the tag on a paired device's HELLO verifies (PROTOCOL_v4 section 6.1). An RPH2 tail
     * verifies under the pair's K5. An RPH1 tail is only taken from a device that has never sent a
     * hybrid key, and not at all when [requirePq]: from anyone else it is a downgrade.
     */
    fun verifyTag(from: String, auth: WireProtocol.HelloAuthTail, nowMs: Long, requirePq: Boolean): TagVerdict {
        if (auth.version == 2) {
            val k5 = exchange.k5(from, PqPair.HELLO_INFO) ?: return TagVerdict.BAD
            return if (HelloAuth.verifyV2(k5, auth, nowMs)) TagVerdict.GOOD else TagVerdict.BAD
        }
        if (requirePq || exchange.mode(from) != PqMode.CLASSIC) return TagVerdict.NOT_POST_QUANTUM
        return if (HelloAuth.verify(myScalar, myHandle, from, auth, nowMs)) TagVerdict.GOOD else TagVerdict.BAD
    }

    companion object {
        /** REFUSE reason: this device only takes post-quantum transfers from that sender. */
        const val REFUSE_PQ = "pq"

        /**
         * REFUSE reason (5.0.2): the receiver can't write to the folder it saves in. Senders older
         * than this show any reason but [REFUSE_PQ] as "not paired", which is the wrong cause but
         * still a failed send. Without it they show the file as sent.
         */
        const val REFUSE_FOLDER = "folder"
    }
}
