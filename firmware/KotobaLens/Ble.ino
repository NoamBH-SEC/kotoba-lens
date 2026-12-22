// Kotoba Lens clip firmware: Bluetooth: pairing, security and receiving commands.
// Part of the KotobaLens sketch: the Arduino tools join every .ino here into one file, KotobaLens.ino
// first and then the rest in name order, so shared state and types live in KotobaLens.ino.

// ---------------------------------------------------------------------
//  Bluetooth: only your bonded phone can use the clip
// ---------------------------------------------------------------------

class ServerCB : public NimBLEServerCallbacks {
 public:
  void onConnect(NimBLEServer *s, NimBLEConnInfo &info) {
    connected = true;
    secured = false;
    connHandle = info.getConnHandle();
    bondsAtConnect = NimBLEDevice::getNumBonds();
    NimBLEDevice::startSecurity(connHandle);   // ask the phone to encrypt (or pair)
  }
  void onDisconnect(NimBLEServer *s, NimBLEConnInfo &info, int reason) {
    lastBleReason = reason;
    bleDrops++;
    connected = false;
    secured = false;
    connHandle = 0xFFFF;
    disconnectedAt = millis();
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
    bool newBond = NimBLEDevice::getNumBonds() > bondsAtConnect;
    if (newBond && !pairingOpen()) {           // a stranger tried to pair: refuse
      NimBLEDevice::deleteBond(info.getIdAddress());
      server->disconnect(info.getConnHandle());
      return;
    }
    pairingUntil = 0;
    secured = true;
    server->updateConnParams(info.getConnHandle(), 24, 40, 0, 400);  // 30-50 ms, saves power
  }
};

void queueRx(const uint8_t *d, size_t n) {
  if (!secured || n == 0 || n > 520) return;
  RxMsg m;
  m.data = (uint8_t *)malloc(n);
  if (!m.data) return;
  memcpy(m.data, d, n);
  m.len = n;
  if (xQueueSend(rxQueue, &m, 0) != pdTRUE) free(m.data);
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
  pairingUntil = (millis() + PAIRING_WINDOW_MS) | 1;   // 2 minutes to pair a phone (never 0: no window)
  if (connected) server->disconnect(connHandle);
  Serial.println("Pairing mode: pair from the app within 2 minutes");
}
