/* Lumen HTTP local | Arduino UNO R4 WiFi
 * LDR: 5V -- LDR -- A0 -- resistencia de 10 kOhm -- GND.
 * LED integrado (D13). En Lumen, usa HTTP, puerto 80 y la IP del monitor serie.
 *
 * Calibracion por monitor serie (115200 baud, enviar una letra + Enter):
 *   d = el valor actual es "oscuro" (0%)     b = el valor actual es "claro" (100%)
 *   r = volver al rango completo             p = ver calibracion actual
 * La calibracion se guarda en EEPROM y sobrevive a reinicios.
 */

#include <Arduino.h>
#include <EEPROM.h>
#include <WiFiS3.h>
#include <stddef.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>

constexpr char WIFI_SSID[] = "howerf";
constexpr char WIFI_PASSWORD[] = "awadeowo123";  // Completa aquí la clave de howerf.
constexpr int SENSOR_PIN = A0;
constexpr int LED_PIN = LED_BUILTIN;  // D13 en la UNO R4 WiFi
constexpr uint16_t ADC_MAX = 4095;
constexpr uint16_t LIGHT_MAX = 1023;
constexpr int MIN_SPAN = 100;          // diferencia minima oscuro/claro (cuentas ADC)
constexpr int LED_HYSTERESIS = 8;      // evita parpadeo cerca del umbral (escala 0-1023)
constexpr bool PRINT_DEBUG = true;
constexpr uint32_t PRINT_MS = 500;
constexpr uint32_t SAMPLE_MS = 100;
constexpr uint32_t WIFI_RETRY_MS = 15000;
constexpr uint32_t WIFI_CHECK_MS = 3000;
constexpr uint32_t HTTP_TIMEOUT_MS = 2000;
constexpr uint32_t HTTP_POLL_MS = 25;
constexpr size_t MAX_BODY = 128;

enum Mode : uint8_t { ABOVE = 0, BELOW = 1 };
uint16_t threshold = 716;
Mode mode = BELOW;
uint16_t light = 0;
uint16_t rawAverage = 0;
uint16_t rawDark = 0;
uint16_t rawBright = ADC_MAX;
bool led = false;
bool sensorReady = false;
uint32_t lastSample = 0;

WiFiServer server(80);
IPAddress serverIp;
bool wifiConfigured = false;
bool firmwarePrinted = false;
uint32_t lastWifiCheck = 0;
uint32_t lastWifiAttempt = 0;

WiFiClient client;
char requestText[256];  // Se reutiliza para cada línea y para el cuerpo.
size_t used = 0;
size_t headerBytes = 0;
int contentLength = -1;
bool jsonContent = false;
bool firstLine = true;
bool readingBody = false;
uint32_t requestStarted = 0;
enum Route : uint8_t { STATUS, LIGHT, CONFIG };
Route route = STATUS;

// Mismo formato y direcciones EEPROM que el sketch v1.1.
struct ConfigRecord {
  uint32_t magic;
  uint32_t sequence;
  uint16_t threshold;
  uint16_t scale;
  uint8_t mode;
  uint8_t version;
  uint16_t reserved;
  uint32_t crc;
};
static_assert(sizeof(ConfigRecord) == 20 && offsetof(ConfigRecord, crc) == 16,
              "Formato EEPROM incompatible");
constexpr uint32_t CONFIG_MAGIC = 0x4C554D4EUL;
constexpr int EEPROM_SLOT[] = {0, 4096};
int activeSlot = -1;
uint32_t configSequence = 0;
bool storageReady = false;

// Calibracion del sensor: registro propio en EEPROM (no toca los slots de config).
struct CalRecord {
  uint32_t magic;
  uint16_t dark;
  uint16_t bright;
  uint32_t crc;
};
static_assert(sizeof(CalRecord) == 12 && offsetof(CalRecord, crc) == 8,
              "Formato de calibracion incompatible");
constexpr uint32_t CAL_MAGIC = 0x43414C31UL;
constexpr int EEPROM_CAL = 2048;

uint32_t crcBytes(const uint8_t* bytes, size_t length);
uint32_t recordCrc(const ConfigRecord& record);
bool validRecord(const ConfigRecord& record);
bool saveConfig(uint16_t nextThreshold, Mode nextMode);
bool parseConfig(const char* text, uint16_t& nextThreshold, Mode& nextMode);

uint32_t crcBytes(const uint8_t* bytes, size_t length) {
  uint32_t crc = 0xFFFFFFFFUL;
  for (size_t i = 0; i < length; ++i) {
    crc ^= bytes[i];
    for (int bit = 0; bit < 8; ++bit) {
      crc = (crc >> 1) ^ ((crc & 1) ? 0xEDB88320UL : 0);
    }
  }
  return ~crc;
}

uint32_t recordCrc(const ConfigRecord& record) {
  return crcBytes(reinterpret_cast<const uint8_t*>(&record), offsetof(ConfigRecord, crc));
}

bool validRecord(const ConfigRecord& record) {
  return record.magic == CONFIG_MAGIC && record.version == 1 &&
         record.scale == LIGHT_MAX && record.reserved == 0 &&
         record.threshold <= LIGHT_MAX && record.mode <= BELOW &&
         record.crc == recordCrc(record);
}

void loadConfig() {
  storageReady = EEPROM.length() >= EEPROM_SLOT[1] + sizeof(ConfigRecord);
  if (!storageReady) return;

  ConfigRecord previous = {};
  for (int slot = 0; slot < 2; ++slot) {
    ConfigRecord candidate;
    EEPROM.get(EEPROM_SLOT[slot], candidate);
    const uint32_t advance = candidate.sequence - previous.sequence;
    if (!validRecord(candidate)) continue;
    if (activeSlot >= 0 && (advance == 0 || advance >= 0x80000000UL)) continue;
    previous = candidate;
    activeSlot = slot;
  }
  if (activeSlot < 0) return;
  threshold = previous.threshold;
  mode = static_cast<Mode>(previous.mode);
  configSequence = previous.sequence;
}

bool saveConfig(uint16_t nextThreshold, Mode nextMode) {
  if (activeSlot >= 0 && threshold == nextThreshold && mode == nextMode) return true;
  if (!storageReady) return false;

  ConfigRecord next = {CONFIG_MAGIC, configSequence + 1, nextThreshold,
                       LIGHT_MAX, nextMode, 1, 0, 0};
  next.crc = recordCrc(next);
  const int slot = activeSlot == 0 ? 1 : 0;
  EEPROM.put(EEPROM_SLOT[slot], next);
  ConfigRecord check;
  EEPROM.get(EEPROM_SLOT[slot], check);
  if (memcmp(&check, &next, sizeof(next)) != 0) return false;

  activeSlot = slot;
  configSequence = next.sequence;
  threshold = nextThreshold;
  mode = nextMode;
  return true;
}

bool validSpan(uint16_t dark, uint16_t bright) {
  if (dark > ADC_MAX || bright > ADC_MAX) return false;
  const int span = static_cast<int>(bright) - static_cast<int>(dark);
  return span >= MIN_SPAN || span <= -MIN_SPAN;
}

void loadCalibration() {
  if (!storageReady) return;
  CalRecord record;
  EEPROM.get(EEPROM_CAL, record);
  if (record.magic != CAL_MAGIC) return;
  if (record.crc != crcBytes(reinterpret_cast<const uint8_t*>(&record), offsetof(CalRecord, crc))) return;
  if (!validSpan(record.dark, record.bright)) return;
  rawDark = record.dark;
  rawBright = record.bright;
}

bool saveCalibration() {
  if (!storageReady) return false;
  CalRecord record = {CAL_MAGIC, rawDark, rawBright, 0};
  record.crc = crcBytes(reinterpret_cast<const uint8_t*>(&record), offsetof(CalRecord, crc));
  EEPROM.put(EEPROM_CAL, record);
  CalRecord check;
  EEPROM.get(EEPROM_CAL, check);
  return memcmp(&check, &record, sizeof(record)) == 0;
}

void updateLed() {
  bool next = false;
  if (sensorReady) {
    const int t = threshold;
    const int l = light;
    if (mode == ABOVE) {
      next = led ? (l + LED_HYSTERESIS >= t) : (l >= t);
    } else {
      next = led ? (l <= t + LED_HYSTERESIS) : (l <= t);
    }
  }
  if (next != led) {
    led = next;
    digitalWrite(LED_PIN, led ? HIGH : LOW);
  }
}

// Convierte el promedio crudo (ADC) a 0..1023 usando la calibracion.
// Funciona tambien si el cableado esta invertido (rawBright < rawDark).
void computeLight() {
  const long span = static_cast<long>(rawBright) - static_cast<long>(rawDark);
  long scaled = (static_cast<long>(rawAverage) - static_cast<long>(rawDark)) *
                static_cast<long>(LIGHT_MAX) / span;
  if (scaled < 0) scaled = 0;
  else if (scaled > static_cast<long>(LIGHT_MAX)) scaled = LIGHT_MAX;
  light = static_cast<uint16_t>(scaled);
}

void sampleLight() {
  static uint16_t samples[10] = {};
  static unsigned count = 0;
  static unsigned index = 0;
  static uint32_t sum = 0;

  const int raw = analogRead(SENSOR_PIN);
  sensorReady = raw >= 0 && raw <= ADC_MAX;
  if (sensorReady) {
    sum -= samples[index];
    samples[index] = raw;
    sum += raw;
    index = (index + 1) % 10;
    if (count < 10) ++count;
    rawAverage = static_cast<uint16_t>((sum + count / 2) / count);
    computeLight();
  } else {
    memset(samples, 0, sizeof(samples));
    count = index = 0;
    sum = 0;
  }
  updateLed();
}

void printCalibration() {
  Serial.print(F("[CAL] oscuro="));
  Serial.print(rawDark);
  Serial.print(F(" claro="));
  Serial.print(rawBright);
  Serial.print(F(" (raw actual="));
  Serial.print(rawAverage);
  Serial.println(F(")"));
}

void applyCalibration(uint16_t dark, uint16_t bright) {
  if (!validSpan(dark, bright)) {
    Serial.println(F("[CAL] Rechazado: diferencia oscuro/claro menor a 100. "
                     "Captura el otro extremo primero o revisa el cableado."));
    printCalibration();
    return;
  }
  rawDark = dark;
  rawBright = bright;
  computeLight();
  updateLed();
  if (saveCalibration()) {
    Serial.println(F("[CAL] Guardado"));
  } else {
    Serial.println(F("[CAL] Aplicado, pero NO se pudo guardar en EEPROM"));
  }
  printCalibration();
}

void handleSerial() {
  while (Serial.available() > 0) {
    const int c = Serial.read();
    if (c == 'd' || c == 'D') {
      if (sensorReady) applyCalibration(rawAverage, rawBright);
    } else if (c == 'b' || c == 'B') {
      if (sensorReady) applyCalibration(rawDark, rawAverage);
    } else if (c == 'r' || c == 'R') {
      applyCalibration(0, ADC_MAX);
    } else if (c == 'p' || c == 'P') {
      printCalibration();
    }
  }
}

void skipSpace(const char*& text) {
  text += strspn(text, " \t\n\r");
}

bool take(const char*& text, const char* token) {
  skipSpace(text);
  const size_t length = strlen(token);
  if (strncmp(text, token, length) != 0) return false;
  text += length;
  return true;
}

// Contrato de Lumen: dos campos, en cualquier orden.
bool parseConfig(const char* text, uint16_t& nextThreshold, Mode& nextMode) {
  long value = -1;
  int selected = -1;
  if (!take(text, "{")) return false;
  for (int field = 0; field < 2; ++field) {
    if (field && !take(text, ",")) return false;
    if (value < 0 && take(text, "\"threshold\"")) {
      if (!take(text, ":")) return false;
      skipSpace(text);
      if (*text < '0' || *text > '9') return false;
      if (*text == '0' && text[1] >= '0' && text[1] <= '9') return false;
      char* end;
      value = strtol(text, &end, 10);
      if (value > LIGHT_MAX) return false;
      text = end;
    } else if (selected < 0 && take(text, "\"mode\"")) {
      if (!take(text, ":")) return false;
      if (take(text, "\"above\"")) selected = ABOVE;
      else if (take(text, "\"below\"")) selected = BELOW;
      else return false;
    } else {
      return false;
    }
  }
  if (!take(text, "}")) return false;
  skipSpace(text);
  if (*text || value < 0 || selected < 0) return false;
  nextThreshold = static_cast<uint16_t>(value);
  nextMode = static_cast<Mode>(selected);
  return true;
}

void respond(const char* status, const char* body) {
  char response[420];
  const int size = snprintf(response, sizeof(response),
                            "HTTP/1.1 %s\r\nContent-Type: application/json\r\n"
                            "Content-Length: %u\r\nCache-Control: no-store\r\n"
                            "Connection: close\r\n\r\n%s",
                            status, static_cast<unsigned>(strlen(body)), body);
  if (size > 0 && size < static_cast<int>(sizeof(response))) {
    size_t sent = 0;
    for (int attempt = 0; attempt < 3 && sent < static_cast<size_t>(size); ++attempt) {
      sent += client.write(reinterpret_cast<const uint8_t*>(response + sent), size - sent);
    }
    if (sent != static_cast<size_t>(size)) Serial.println(F("[HTTP] Respuesta incompleta"));
  }
  client.stop();
}

void httpError(const char* status, const char* error) {
  char body[80];
  snprintf(body, sizeof(body), "{\"ok\":false,\"error\":\"%s\"}", error);
  Serial.print(F("[HTTP] "));
  Serial.println(error);
  respond(status, body);
}

void handleRequest() {
  char body[210];
  if (route == STATUS) {
    snprintf(body, sizeof(body),
             "{\"ok\":true,\"device\":\"Arduino UNO R4 WiFi\",\"deviceId\":\"lumen-01\","
             "\"firmwareVersion\":\"2.0.0-http\",\"apiVersion\":1,\"max\":%u,"
             "\"sensorReady\":%s,\"storageReady\":%s}", static_cast<unsigned>(LIGHT_MAX),
             sensorReady ? "true" : "false", storageReady ? "true" : "false");
    respond("200 OK", body);
    return;
  }
  if (!sensorReady) {
    httpError("503 Service Unavailable", "sensor_unavailable");
    return;
  }
  if (route == CONFIG) {
    uint16_t nextThreshold;
    Mode nextMode;
    if (!parseConfig(requestText, nextThreshold, nextMode)) {
      httpError("400 Bad Request", "invalid_config");
      return;
    }
    if (!saveConfig(nextThreshold, nextMode)) {
      httpError("503 Service Unavailable", "storage_unavailable");
      return;
    }
    updateLed();
  }
  snprintf(body, sizeof(body),
           "{\"ok\":true,\"light\":%u,\"threshold\":%u,\"mode\":\"%s\",\"led\":%s,\"max\":%u}",
           static_cast<unsigned>(light), static_cast<unsigned>(threshold),
           mode == ABOVE ? "above" : "below", led ? "true" : "false",
           static_cast<unsigned>(LIGHT_MAX));
  respond("200 OK", body);
}

void readRequestLine() {
  char* path = strchr(requestText, ' ');
  char* version = path ? strchr(path + 1, ' ') : nullptr;
  if (!version || (strcmp(version + 1, "HTTP/1.1") && strcmp(version + 1, "HTTP/1.0"))) {
    httpError("400 Bad Request", "invalid_request_line");
    return;
  }
  *path++ = '\0';
  *version = '\0';
  if (!strcmp(path, "/api/status")) route = STATUS;
  else if (!strcmp(path, "/api/light")) route = LIGHT;
  else if (!strcmp(path, "/api/config")) route = CONFIG;
  else {
    httpError("404 Not Found", "not_found");
    return;
  }

  if (strcmp(requestText, route == CONFIG ? "POST" : "GET")) {
    httpError("405 Method Not Allowed", "method_not_allowed");
  }
}

void readHeader() {
  if (!requestText[0]) {
    if (route != CONFIG) handleRequest();
    else if (contentLength < 1) httpError("411 Length Required", "length_required");
    else if (!jsonContent) httpError("415 Unsupported Media Type", "expected_application_json");
    else readingBody = true;
    return;
  }

  char* colon = strchr(requestText, ':');
  if (!colon) {
    httpError("400 Bad Request", "invalid_header");
    return;
  }
  *colon = '\0';
  const char* value = colon + 1;
  skipSpace(value);
  if (!strcasecmp(requestText, "Content-Length")) {
    char* end;
    const long length = strtol(value, &end, 10);
    const char* tail = end;
    skipSpace(tail);
    if (contentLength >= 0 || *value < '0' || *value > '9' || *tail) {
      httpError("400 Bad Request", "invalid_content_length");
    } else if (length > static_cast<long>(MAX_BODY)) {
      httpError("413 Payload Too Large", "body_too_large");
    } else {
      contentLength = length;
    }
  } else if (!strcasecmp(requestText, "Content-Type")) {
    constexpr char JSON[] = "application/json";
    if (!strncasecmp(value, JSON, sizeof(JSON) - 1)) {
      value += sizeof(JSON) - 1;
      skipSpace(value);
      jsonContent = !*value || *value == ';';
    }
  } else if (!strcasecmp(requestText, "Transfer-Encoding")) {
    httpError("400 Bad Request", "unsupported_transfer_encoding");
  }
}

void serviceHttp() {
  if (!server) return;
  static uint32_t lastPoll = 0;
  const uint32_t now = millis();
  if (now - lastPoll < HTTP_POLL_MS) return;
  lastPoll = now;

  if (!client) {
    client = server.available();
    if (!client) return;
    Serial.println(F("[HTTP] Cliente recibido"));
    used = headerBytes = 0;
    contentLength = -1;
    firstLine = true;
    jsonContent = readingBody = false;
    requestStarted = millis();
  }
  if (millis() - requestStarted >= HTTP_TIMEOUT_MS) {
    httpError("408 Request Timeout", "request_timeout");
    return;
  }

  const int available = client.available();
  if (available <= 0) return;
  uint8_t buffer[128];
  const int wanted = available < static_cast<int>(sizeof(buffer)) ? available : sizeof(buffer);
  const int count = client.read(buffer, wanted);
  for (int i = 0; i < count && client; ++i) {
    const char ch = buffer[i];
    if (readingBody) {
      if (ch == '\0') {
        httpError("400 Bad Request", "invalid_config");
        return;
      }
      requestText[used++] = ch;
      if (used == static_cast<size_t>(contentLength)) {
        requestText[used] = '\0';
        handleRequest();
      }
      continue;
    }

    if (++headerBytes > 2048 || used == sizeof(requestText) - 1) {
      httpError("431 Request Header Fields Too Large", "headers_too_large");
      return;
    }
    if (ch == '\n') {
      requestText[used] = '\0';
      if (firstLine) readRequestLine();
      else readHeader();
      firstLine = false;
      used = 0;
    } else if (ch != '\r') {
      if (ch == '\0') {
        httpError("400 Bad Request", "invalid_header");
        return;
      }
      requestText[used++] = ch;
    }
  }
}

void serviceWifi(uint32_t now) {
  if (!wifiConfigured || client || now - lastWifiCheck < WIFI_CHECK_MS) return;
  lastWifiCheck = now;
  int status = WiFi.status();
  if (status != WL_NO_MODULE && !firmwarePrinted) {
    Serial.print(F("[WiFi] Firmware ESP32-S3: "));
    Serial.println(WiFi.firmwareVersion());
    firmwarePrinted = true;
    if (status == WL_CONNECTED) {
      const char* ssid = WiFi.SSID();
      if (!ssid || strcmp(ssid, WIFI_SSID)) {
        WiFi.disconnect();
        status = WL_DISCONNECTED;
      }
    }
  }
  if (status != WL_CONNECTED) {
    if (server) {
      server.end();
      Serial.println(F("[WiFi] Conexion perdida"));
    }
    if (now - lastWifiAttempt < WIFI_RETRY_MS) return;
    if (status == WL_NO_MODULE) {
      Serial.println(F("[WiFi] WL_NO_MODULE"));
      lastWifiAttempt = millis();
      return;
    }
    Serial.print(F("[WiFi] Conectando a "));
    Serial.println(WIFI_SSID);
    status = WiFi.begin(WIFI_SSID, WIFI_PASSWORD);
    lastWifiAttempt = millis();
    if (status != WL_CONNECTED) {
      Serial.print(F("[WiFi] Estado: "));
      Serial.println(status);
      return;
    }
  }
  const IPAddress ip = WiFi.localIP();
  if (ip == IPAddress(0, 0, 0, 0)) {
    if (server) server.end();
    Serial.println(F("[WiFi] Esperando IP por DHCP"));
    return;
  }
  if (server && ip == serverIp) return;
  if (server) server.end();
  server.begin();
  if (server) {
    serverIp = ip;
    Serial.print(F("[HTTP] Disponible: http://"));
    Serial.print(ip);
    Serial.println(F("/api/status"));
  } else {
    Serial.println(F("[HTTP] No se pudo abrir el puerto 80"));
  }
}

void setup() {
  Serial.begin(115200);
  pinMode(LED_PIN, OUTPUT);
  digitalWrite(LED_PIN, LOW);
  analogReadResolution(12);
  loadConfig();
  loadCalibration();
  sampleLight();
  lastSample = millis();
  Serial.println(F("[CAL] Comandos: d=oscuro b=claro r=reiniciar p=ver"));
  printCalibration();
  wifiConfigured = WIFI_PASSWORD[0] != '\0';
  if (!wifiConfigured) {
    Serial.println(F("[WiFi] Completa WIFI_PASSWORD; el LED funciona en modo local"));
    return;
  }
  WiFi.setTimeout(3500);
  lastWifiAttempt = millis() - WIFI_RETRY_MS;
}

void loop() {
  const uint32_t now = millis();
  if (now - lastSample >= SAMPLE_MS) {
    lastSample = now;
    sampleLight();
  }
  handleSerial();
  serviceWifi(now);
  serviceHttp();

  static uint32_t lastPrint = 0;
  if (PRINT_DEBUG && now - lastPrint >= PRINT_MS) {
    lastPrint = now;
    Serial.print(F("raw="));
    Serial.print(rawAverage);
    Serial.print(F(" luz="));
    Serial.print(light);
    Serial.print(F("/"));
    Serial.print(LIGHT_MAX);
    Serial.print(F(" led="));
    Serial.println(led ? 1 : 0);
  }
}