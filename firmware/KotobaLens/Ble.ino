// Kotoba Lens clip firmware: Bluetooth: pairing, security and receiving commands.
// Part of the KotobaLens sketch: the Arduino tools join every .ino here into one file, KotobaLens.ino
// first and then the rest in name order, so shared state and types live in KotobaLens.ino.

// ---------------------------------------------------------------------
//  Bluetooth: only your bonded phone can use the clip
// ---------------------------------------------------------------------

#if defined(USING_NIMBLE_ARDUINO_HEADERS)
#include "nimble/nimble/host/include/host/ble_store.h"
#else
#include "host/ble_store.h"
#endif

// The stored keys of the paired phone, as they were when this connection started. A link is only the owner's
// if it uses one of them: counting bonds isn't enough (a pairing that stores nothing, or that replaces the
// phone's bond under the same address, doesn't change the count).
static uint8_t ownerKeys[CONFIG_BT_NIMBLE_MAX_BONDS][16];
static int ownerKeyCount = 0;

static bool storedKey(const NimBLEAddress &who, uint8_t out[16]) {
  ble_store_key_sec k = {};
  ble_store_value_sec v = {};
  k.peer_addr = *who.getBase();
  if (ble_store_read_our_sec(&k, &v) != 0 || !v.ltk_present) return false;
  memcpy(out, v.ltk, 16);
  return true;
}

class ServerCB : public NimBLEServerCallbacks {
 public:
  void onConnect(NimBLEServer *s, NimBLEConnInfo &info) {
    connectedAt = millis();
    phoneHeard = false;
    peerMtu = 23;                              // until this phone has agreed on more (the last one's doesn't count)
    secured = false;
    connected = true;
    connHandle = info.getConnHandle();
    bondsAtConnect = NimBLEDevice::getNumBonds();
    ownerKeyCount = 0;
    for (int i = 0; i < bondsAtConnect && ownerKeyCount < CONFIG_BT_NIMBLE_MAX_BONDS; i++)
      if (storedKey(NimBLEDevice::getBondedAddress(i), ownerKeys[ownerKeyCount])) ownerKeyCount++;
    NimBLEDevice::startSecurity(connHandle);   // ask the phone to encrypt (or pair)
  }
  void onDisconnect(NimBLEServer *s, NimBLEConnInfo &info, int reason) {
    lastBleReason = reason;
    bleDrops++;
    disconnectedAt = millis();                 // first: with the old time the main loop could go straight to sleep
    connected = false;
    secured = false;
    connHandle = 0xFFFF;
    // Only a note for the main loop: stopping a recording releases the microphone and touches state the
    // main loop owns, which must not happen on the Bluetooth task. Repeated callbacks just set it again.
    bleDisconnectPending = true;
  }
  void onMTUChange(uint16_t m, NimBLEConnInfo &info) { peerMtu = m; }
  void onAuthenticationComplete(NimBLEConnInfo &info) {
    if (!info.isEncrypted()) {                  // pairing failed or refused
      server->disconnect(info.getConnHandle());
      return;
    }
    uint8_t key[16];
    bool known = false;
    if (info.isBonded() && storedKey(info.getIdAddress(), key))
      for (int i = 0; i < ownerKeyCount; i++) known |= memcmp(key, ownerKeys[i], 16) == 0;
    if (!pairingAccepts(info.isBonded(), known, pairingOpen())) {   // a stranger: refuse
      if (info.isBonded()) NimBLEDevice::deleteBond(info.getIdAddress());
      server->disconnect(info.getConnHandle());
      return;
    }
    if (!owned) { owned = true; prefs.putBool("owned", true); }
    pairingUntil = 0;
    secured = true;
    server->updateConnParams(info.getConnHandle(), 24, 40, 0, 400);  // 30-50 ms, saves power
  }
};

void queueRx(const uint8_t *d, size_t n) {
  if (!secured || n == 0 || n > 520) return;
  phoneHeard = true;
  RxMsg m;
  m.data = (uint8_t *)malloc(n);
  if (!m.data) { rxLost++; return; }
  memcpy(m.data, d, n);
  m.len = n;
  if (xQueueSend(rxQueue, &m, 0) != pdTRUE) { free(m.data); rxLost++; }
}

// Both callback styles are declared so this builds with older and newer NimBLE 2.x.
class RxCB : public NimBLECharacteristicCallbacks {
 public:
  void onWrite(NimBLECharacteristic *c, NimBLEConnInfo &info) {
    NimBLEAttValue v = c->getValue();
    queueRx(v.data(), v.size());
  }
  uint8_t onWrite(NimBLECharacteristic *c, NimBLEAttValue &v, NimBLEConnInfo &info) {
    queueRx(v.data(), v.size());
    return 0;
  }
};

void bleInit() {
  NimBLEDevice::init(DEVICE_NAME);
  NimBLEDevice::setMTU(517);
  NimBLEDevice::setSecurityAuth(true, false, true);         // bond, secure connections
  NimBLEDevice::setSecurityIOCap(BLE_HS_IO_NO_INPUT_OUTPUT);
  // Once a phone has paired, losing its bond must not open the clip to whoever comes next (only the button does).
  owned = prefs.getBool("owned", false) || NimBLEDevice::getNumBonds() > 0;
  server = NimBLEDevice::createServer();
  server->setCallbacks(new ServerCB());
  server->advertiseOnDisconnect(true);

  NimBLEService *svc = server->createService(SERVICE_UUID);
  txChar = svc->createCharacteristic(TX_CHAR_UUID, NIMBLE_PROPERTY::NOTIFY);
  rxChar = svc->createCharacteristic(RX_CHAR_UUID, NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_NR);
  rxChar->setCallbacks(new RxCB());
  svc->start();

  if (dividerFitted) {
    NimBLEService *bs = server->createService("180F");
    batChar = bs->createCharacteristic("2A19", NIMBLE_PROPERTY::READ | NIMBLE_PROPERTY::NOTIFY);
    uint8_t p = 0;
    batChar->setValue(&p, 1);
    bs->start();
  }
  NimBLEService *dis = server->createService("180A");
  NimBLECharacteristic *fw = dis->createCharacteristic("2A26", NIMBLE_PROPERTY::READ);
  fw->setValue((const uint8_t *)FW_VERSION, strlen(FW_VERSION));
  dis->start();

  NimBLEAdvertising *adv = NimBLEDevice::getAdvertising();
  adv->addServiceUUID(SERVICE_UUID);
  adv->setMinInterval(160);   // 100 ms
  adv->setMaxInterval(320);   // 200 ms: slower advertising saves power
  adv->start();
}

void openPairing() {
  NimBLEDevice::deleteAllBonds();
  owned = false;
  prefs.putBool("owned", false);
  pairingUntil = (millis() + PAIRING_WINDOW_MS) | 1;   // 2 minutes to pair a phone (never 0: no window)
  if (connected) server->disconnect(connHandle);
  Serial.println("Pairing mode: pair from the app within 2 minutes");
}
