package cl.inacap.lumen

import android.app.Application
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.MemoryCacheSettings
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.Source
import kotlinx.coroutines.tasks.await

class LumenApplication : Application() {
    internal val cloud by lazy { FirebaseGateway.create(this) }
}

internal class FirebaseGateway private constructor(
    val auth: FirebaseAuth,
    private val firestore: FirebaseFirestore
) {
    suspend fun authenticate(email: String, password: String, register: Boolean) {
        val task = if (register) auth.createUserWithEmailAndPassword(email, password)
        else auth.signInWithEmailAndPassword(email, password)
        task.await()
    }

    private fun events(uid: String) =
        firestore.collection("users").document(uid).collection("events")

    suspend fun upload(uid: String, pending: List<Event>) {
        check(auth.currentUser?.uid == uid)
        if (pending.isEmpty()) return
        val collection = events(uid)
        firestore.runTransaction { transaction ->
            val refs = pending.map { collection.document(it.id) }
            val snapshots = refs.map { transaction.get(it) }
            pending.forEachIndexed { index, event ->
                val fields = mapOf(
                    "at" to event.at, "type" to event.type, "details" to event.details, "source" to event.source
                )
                val snapshot = snapshots[index]
                if (snapshot.exists()) {
                    check(snapshot.data == fields) { "Identificador de evento duplicado." }
                } else {
                    transaction.set(refs[index], fields)
                }
            }
            true
        }.await()
    }

    suspend fun history(uid: String): List<Event> {
        check(auth.currentUser?.uid == uid)
        return events(uid).orderBy("at", Query.Direction.DESCENDING).limit(200)
            .get(Source.SERVER).await().documents.mapNotNull { doc ->
                Event(doc.id, doc.getLong("at") ?: return@mapNotNull null,
                    doc.getString("type") ?: return@mapNotNull null,
                    doc.getString("details") ?: return@mapNotNull null,
                    doc.getString("source") ?: return@mapNotNull null)
            }
    }

    companion object {
        fun create(application: Application): FirebaseGateway? {
            val app = if (BuildConfig.USE_FIREBASE_EMULATORS) {
                val options = FirebaseOptions.Builder()
                    .setProjectId("demo-lumen")
                    .setApplicationId("1:1234567890:android:0000000000000000")
                    .setApiKey("demo-lumen-local-only")
                    .build()
                FirebaseApp.initializeApp(application, options, "lumen-demo")
            } else {
                FirebaseApp.getApps(application).firstOrNull { it.name == FirebaseApp.DEFAULT_APP_NAME }
                    ?: return null
            }
            val auth = FirebaseAuth.getInstance(app)
            if (BuildConfig.USE_FIREBASE_EMULATORS) auth.useEmulator("10.0.2.2", 9099)
            val firestore = FirebaseFirestore.getInstance(app)
            firestore.firestoreSettings = FirebaseFirestoreSettings.Builder()
                .setLocalCacheSettings(MemoryCacheSettings.newBuilder().build()).build()
            if (BuildConfig.USE_FIREBASE_EMULATORS) {
                firestore.useEmulator("10.0.2.2", 8080)
            }
            return FirebaseGateway(auth, firestore)
        }
    }
}
