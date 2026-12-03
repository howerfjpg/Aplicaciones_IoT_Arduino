package cl.inacap.lumen

import android.app.Application
import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.os.SystemClock
import android.util.Patterns
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.*
import androidx.lifecycle.*
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthWeakPasswordException
import kotlinx.coroutines.*

enum class FeedbackScope { LOGIN, HOME, SETTINGS }

data class Feedback(
    val text: String,
    val isError: Boolean,
    val scope: FeedbackScope,
    val id: Long
)

class MainActivity : ComponentActivity() {
    private val model by lazy { ViewModelProvider(this)[LumenModel::class.java] }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            val dark = model.darkMode ?: isSystemInDarkTheme()
            LaunchedEffect(dark) {
                val style = if (dark) {
                    SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                } else {
                    SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            LumenApp(model, dark)
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                launch { model.poll() }
                launch { model.syncLoop() }
            }
        }
    }
}

class LumenModel(app: Application) : AndroidViewModel(app) {
    private val store = Store(app)
    private val cloud = (app as LumenApplication).cloud
    private val repo = LumenRepository(store, cloud)
    val firebaseReady = cloud != null
    val firebaseEmulators = BuildConfig.USE_FIREBASE_EMULATORS

    var darkMode by mutableStateOf(store.darkMode())
        private set
    var sessionLoading by mutableStateOf(firebaseReady)
        private set
    var owner by mutableStateOf<String?>(null)
        private set
    var email by mutableStateOf<String?>(null)
        private set
    var config by mutableStateOf(ConnectionConfig())
        private set
    var configVersion by mutableIntStateOf(0)
        private set
    var hasDeviceToken by mutableStateOf(false)
        private set
    var reading by mutableStateOf<Reading?>(null)
        private set
    var lastAt by mutableLongStateOf(0)
        private set
    var online by mutableStateOf(false)
        private set
    var feedback by mutableStateOf<Feedback?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var applying by mutableStateOf(false)
        private set
    var editThreshold by mutableIntStateOf(0)
        private set
    var editMode by mutableStateOf(Mode.BELOW)
        private set
    var dirty by mutableStateOf(false)
        private set
    var manual by mutableStateOf(false)
        private set
    var manualLight by mutableIntStateOf(0)
        private set
    var simulatedOffline by mutableStateOf(false)
        private set
    var syncState by mutableStateOf("")
        private set

    private var localEvents by mutableStateOf(emptyList<Event>())
    private var cloudEvents by mutableStateOf(emptyList<Event>())
    val events by derivedStateOf {
        (localEvents + cloudEvents).distinctBy(Event::id).sortedByDescending(Event::at).take(200)
    }

    private var sessionJob: Job? = null
    private var feedbackJob: Job? = null
    private var feedbackSeq = 0L
    private var device = repo.device(config, null)
    private var generation = 0
    private var mutation = 0
    private var sampledAt = 0L
    private var lastPoll = 0L
    private var failures = 0
    private var observed: Boolean? = null
    private var lastSyncAt = 0L
    private val authListener = FirebaseAuth.AuthStateListener { updateSession(it) }

    val canApply get() = online && !applying && !busy && dirty &&
        (config.simulated || config.scheme == "http" || hasDeviceToken)

    init {
        cloud?.auth?.addAuthStateListener(authListener)
    }

    override fun onCleared() {
        cloud?.auth?.removeAuthStateListener(authListener)
        feedbackJob?.cancel()
        super.onCleared()
    }

    fun setDarkMode(enabled: Boolean) {
        darkMode = enabled
        store.setDarkMode(enabled)
    }

    fun clearFeedback() {
        feedbackJob?.cancel()
        feedback = null
    }

    private fun notify(text: String, isError: Boolean, scope: FeedbackScope) {
        feedbackJob?.cancel()
        feedback = Feedback(text, isError, scope, ++feedbackSeq)
        feedbackJob = viewModelScope.launch {
            delay(5_000)
            feedback = null
        }
    }

    private fun resetConnection(saved: ConnectionConfig, token: String?) {
        generation++
        config = saved
        device = repo.device(saved, token)
        hasDeviceToken = !token.isNullOrBlank()
        reading = null
        lastAt = 0
        online = false
        editThreshold = 0
        editMode = Mode.BELOW
        dirty = false
        sampledAt = 0
        lastPoll = 0
        failures = 0
        observed = null
        manual = false
        simulatedOffline = false
        manualLight = config.max / 2
    }

    private fun updateSession(auth: FirebaseAuth) {
        val user = auth.currentUser
        if (user != null && owner == user.uid) return
        sessionJob?.cancel()
        owner = null
        email = null
        localEvents = emptyList()
        cloudEvents = emptyList()
        lastSyncAt = 0
        syncState = ""
        resetConnection(ConnectionConfig(), null)
        configVersion++
        sessionLoading = user != null
        if (user == null) return

        val uid = user.uid
        sessionJob = viewModelScope.launch {
            try {
                val (saved, token, history) = withContext(Dispatchers.IO) {
                    Triple(store.config(uid), store.token(uid), store.history(uid))
                }
                if (auth.currentUser?.uid == uid) {
                    resetConnection(saved, token)
                    configVersion++
                    localEvents = history
                    email = user.email
                    owner = uid
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notify("No se pudieron cargar los datos locales de la cuenta.", isError = true, FeedbackScope.LOGIN)
                auth.signOut()
            } finally {
                if (auth.currentUser?.uid == uid) sessionLoading = false
            }
        }
    }

    fun login(email: String, password: String, register: Boolean) = action(FeedbackScope.LOGIN) {
        val service = cloud ?: return@action
        val address = email.trim()
        require(address.length <= 254 && Patterns.EMAIL_ADDRESS.matcher(address).matches()) {
            "Ingresa un correo electrónico válido."
        }
        require(password.isNotBlank() && (!register || password.length >= 8)) {
            if (register) "Elige una contraseña de al menos 8 caracteres." else "Ingresa tu contraseña."
        }
        try {
            service.authenticate(address, password, register)
        } catch (e: CancellationException) {
            throw e
        } catch (_: FirebaseAuthWeakPasswordException) {
            notify("La contraseña no cumple la política de seguridad del proyecto.", isError = true, FeedbackScope.LOGIN)
        } catch (_: FirebaseTooManyRequestsException) {
            notify("Hubo demasiados intentos. Vuelve a probar más tarde.", isError = true, FeedbackScope.LOGIN)
        } catch (_: FirebaseNetworkException) {
            notify("Firebase no responde. Comprueba tu conexión.", isError = true, FeedbackScope.LOGIN)
        } catch (_: Exception) {
            notify(
                if (register) "No se pudo crear la cuenta. Si ya tienes una, intenta iniciar sesión."
                else "No se pudo iniciar sesión. Revisa tu correo y contraseña.",
                isError = true,
                FeedbackScope.LOGIN
            )
        }
    }

    fun logout() {
        val auth = cloud?.auth ?: return
        auth.signOut()
        updateSession(auth)
        clearFeedback()
    }

    fun edit(threshold: Int = editThreshold, mode: Mode = editMode) {
        editThreshold = threshold
        editMode = mode
        dirty = reading?.let { it.threshold != threshold || it.mode != mode } ?: false
    }

    fun enableManual(enabled: Boolean) {
        manual = enabled
        (device as? Simulator)?.manual = manualLight.takeIf { enabled }
    }

    fun setLight(value: Int) {
        manualLight = value
        (device as? Simulator)?.manual = value
    }

    fun toggleOffline() {
        simulatedOffline = !simulatedOffline
        (device as? Simulator)?.offline = simulatedOffline
        if (simulatedOffline) {
            mutation++
            online = false
        }
    }

    fun toggleSimulation(enabled: Boolean) {
        val uid = owner ?: return
        if (config.simulated == enabled || busy || applying) return
        val next = config.copy(simulated = enabled)
        busy = true
        clearFeedback()
        viewModelScope.launch {
            try {
                val token = withContext(Dispatchers.IO) {
                    store.save(uid, next, null)
                    store.token(uid)
                }
                if (owner == uid) {
                    resetConnection(next, token)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notify("No se pudo actualizar el modo de simulación.", isError = true, FeedbackScope.SETTINGS)
            } finally {
                busy = false
            }
        }
    }

    private fun action(scope: FeedbackScope, block: suspend () -> Unit) {
        if (busy || applying) return
        busy = true
        clearFeedback()
        viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: IllegalArgumentException) {
                notify(e.message ?: "Revisa los datos ingresados.", isError = true, scope)
            }
            catch (_: Exception) {
                notify("No se pudo completar la operación.", isError = true, scope)
            }
            finally { busy = false }
        }
    }

    fun save(next: ConnectionConfig, newToken: String, clearToken: Boolean) = action(FeedbackScope.SETTINGS) {
        val uid = owner ?: return@action
        require(runCatching { next.validate() }.isSuccess) { "Revisa el host, puerto, intervalo y escala." }
        require(newToken.isEmpty() || newToken.matches(Regex("[!-~]{1,512}"))) {
            "El token debe tener hasta 512 caracteres y no incluir espacios."
        }
        val old = config
        val newOrigin = old.scheme != next.scheme || old.host != next.host || old.port != next.port
        val replacement = when {
            clearToken -> ""
            newToken.isNotEmpty() -> newToken
            newOrigin -> ""
            else -> null
        }
        val token = withContext(Dispatchers.IO) {
            store.save(uid, next, replacement)
            store.token(uid)
        }
        if (owner == uid) {
            resetConnection(next, token)
            configVersion++
            notify("Ajustes guardados.", isError = false, FeedbackScope.SETTINGS)
        }
    }

    fun probe() = action(FeedbackScope.SETTINGS) {
        val target = device
        val current = config
        require(runCatching { current.validate() }.isSuccess) {
            "Guarda un host y configuración válidos antes de probar la conexión."
        }
        withContext(Dispatchers.IO) { target.status(); target.read() }
        notify("Conexión y lectura correctas.", isError = false, FeedbackScope.SETTINGS)
    }

    private suspend fun record(uid: String, type: String, details: String, current: ConnectionConfig, stamp: Int) {
        try {
            val updated = withContext(Dispatchers.IO) {
                store.record(uid, type, details, if (current.simulated) "Simulación" else "Arduino")
                store.history(uid)
            }
            if (stamp == generation) localEvents = updated
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (stamp == generation) notify("No se pudo guardar el historial.", isError = true, FeedbackScope.HOME)
        }
    }

    suspend fun poll() {
        if (SystemClock.elapsedRealtime() - lastPoll > config.period * 1000L) online = false
        while (currentCoroutineContext().isActive) {
            val uid = owner
            if (uid == null || applying || busy) {
                delay(250)
                continue
            }
            val stamp = generation
            val revision = mutation
            val target = device
            val current = config
            val result = try { withContext(Dispatchers.IO) { target.read() } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
            if (stamp != generation || revision != mutation || applying || busy) continue

            val old = observed
            if (result != null) {
                val previous = reading
                val now = SystemClock.elapsedRealtime()
                failures = 0
                lastPoll = now
                online = true
                observed = true
                reading = result
                lastAt = System.currentTimeMillis()
                if (!dirty || (editThreshold == result.threshold && editMode == result.mode)) {
                    edit(result.threshold, result.mode)
                }
                if (old != true) record(uid, "Conexión disponible", "Lectura recibida", current, stamp)
                if (previous != null && (previous.threshold != result.threshold || previous.mode != result.mode)) {
                    record(uid, "Configuración actualizada", describe(result, current.max), current, stamp)
                }
                if (sampledAt == 0L || now - sampledAt >= 30_000) {
                    record(uid, "Lectura", describe(result, current.max), current, stamp)
                    if (stamp == generation) sampledAt = now
                }
            } else {
                online = false
                observed = false
                failures = (failures + 1).coerceAtMost(5)
                if (old == true) record(uid, "Desconexión", "Se conserva la última lectura", current, stamp)
            }
            if (stamp == generation) {
                delay(maxOf(current.period, if (failures == 0) 0 else 1 shl failures) * 1000L)
            }
        }
    }

    fun apply() {
        if (!canApply) return
        val uid = owner ?: return
        val current = config
        val target = device
        val stamp = generation
        val threshold = editThreshold
        val mode = editMode
        mutation++
        applying = true
        clearFeedback()
        viewModelScope.launch {
            try {
                val confirmed = withContext(Dispatchers.IO) { target.apply(threshold, mode) }
                if (stamp != generation) return@launch
                reading = reading?.copy(threshold = confirmed.threshold, mode = confirmed.mode, led = confirmed.led)
                edit(confirmed.threshold, confirmed.mode)
                notify("Configuración confirmada.", isError = false, FeedbackScope.HOME)
                reading?.let { record(uid, "Configuración confirmada", describe(it, current.max), current, stamp) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (stamp == generation) {
                    online = false
                    notify("Sin confirmación. Espera la próxima lectura para comprobar el estado.", isError = true, FeedbackScope.HOME)
                }
            } finally {
                applying = false
            }
        }
    }

    suspend fun syncLoop() {
        while (currentCoroutineContext().isActive) {
            val uid = owner
            val now = SystemClock.elapsedRealtime()
            if (uid != null && (lastSyncAt == 0L || now - lastSyncAt >= 45_000)) {
                lastSyncAt = now
                val updated = try { withTimeoutOrNull(15_000) { repo.uploadPending(uid) } }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
                if (owner == uid) syncState = when {
                    updated == null -> "Sincronización pendiente. Se reintentará."
                    updated > 0 -> "Historial enviado a Firestore."
                    syncState.startsWith("Historial enviado") -> syncState
                    else -> "Sin cambios pendientes en este teléfono."
                }
            }
            delay(5000)
        }
    }

    suspend fun refreshCloudHistory() {
        val uid = owner ?: return
        val remote = try { withTimeoutOrNull(10_000) { repo.remoteHistory(uid) } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
        if (owner == uid && remote != null) cloudEvents = remote
    }

    private fun describe(r: Reading, max: Int) =
        "${r.light}/$max · Umbral ${r.threshold} · ${r.mode.label} · LED ${if (r.led) "encendido" else "apagado"}"
}
