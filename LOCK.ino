#include <BLEDevice.h>
#include <BLEServer.h>
#include <BLEUtils.h>
#include <BLE2902.h>

// -------- Servo settings --------
#define SERVO_PIN 18
#define PWM_FREQ 50
#define PWM_RESOLUTION 16
#define SERVO_DELAY 5000

// -------- DPS settings --------
#define DOOR_SWITCH_PIN 23
bool waitingToRelock = false;
unsigned long unlockTime = 0;

// SG90-ish starting values at 50 Hz, 16-bit
#define SERVO_LOCK   3277   // ~1.0 ms pulse
#define SERVO_CENTER 4915   // ~1.5 ms pulse
#define SERVO_UNLOCK 6554   // ~2.0 ms pulse

// -------- BLE UUIDs --------
#define SERVICE_UUID        "12345678-1234-1234-1234-1234567890ab"
#define COMMAND_CHAR_UUID   "12345678-1234-1234-1234-1234567890ac"
#define STATUS_CHAR_UUID    "12345678-1234-1234-1234-1234567890ad"

BLECharacteristic *pStatusCharacteristic;
bool deviceConnected = false;

const String CORRECT_PIN = "1234";

void moveServoTo(uint32_t duty) {
  ledcWrite(SERVO_PIN, duty);
}

bool doorIsClosed(){
  return digitalRead(DOOR_SWITCH_PIN) == LOW;
}

void lockDoor() {
  moveServoTo(SERVO_LOCK);
  Serial.println("Door locked");
  if (pStatusCharacteristic) {
    pStatusCharacteristic->setValue("LOCKED");
    pStatusCharacteristic->notify();
  }
}

void unlockDoor() {
  moveServoTo(SERVO_UNLOCK);
  Serial.println("Door unlocked");
  if (pStatusCharacteristic) {
    pStatusCharacteristic->setValue("UNLOCKED");
    pStatusCharacteristic->notify();
  }
}

class MyServerCallbacks : public BLEServerCallbacks {
  void onConnect(BLEServer* pServer) override {
    deviceConnected = true;
    Serial.println("BLE client connected");
  }

  void onDisconnect(BLEServer* pServer) override {
    deviceConnected = false;
    Serial.println("BLE client disconnected");
    BLEDevice::startAdvertising();
  }
};

class CommandCallbacks : public BLECharacteristicCallbacks {
  void onWrite(BLECharacteristic *pCharacteristic) override {
    String value = pCharacteristic->getValue().c_str();
    value.trim();

    Serial.print("Received PIN: ");
    Serial.println(value);

    if (value == CORRECT_PIN) {
      unlockDoor();
      if (pStatusCharacteristic) {
        pStatusCharacteristic->setValue("PIN_OK");
        pStatusCharacteristic->notify();
      }
      waitingToRelock = true;
      unlockTime = millis();

    } else {
      lockDoor();
      Serial.println("Wrong PIN");
      if (pStatusCharacteristic) {
        pStatusCharacteristic->setValue("BAD_PIN");
        pStatusCharacteristic->notify();
      }
    }
  }
};

void setup() {
  Serial.begin(115200);

  pinMode(DOOR_SWITCH_PIN, INPUT_PULLUP);

  // Servo PWM setup (ESP32 core 3.x style)
  ledcAttach(SERVO_PIN, PWM_FREQ, PWM_RESOLUTION);
  moveServoTo(SERVO_LOCK);

  // BLE setup
  BLEDevice::init("ESP32_Lock");
  BLEServer *pServer = BLEDevice::createServer();
  pServer->setCallbacks(new MyServerCallbacks());

  BLEService *pService = pServer->createService(SERVICE_UUID);

  // Writable command characteristic
  BLECharacteristic *pCommandCharacteristic = pService->createCharacteristic(
    COMMAND_CHAR_UUID,
    BLECharacteristic::PROPERTY_WRITE
  );
  pCommandCharacteristic->setCallbacks(new CommandCallbacks());

  // Notify/read status characteristic
  pStatusCharacteristic = pService->createCharacteristic(
    STATUS_CHAR_UUID,
    BLECharacteristic::PROPERTY_READ |
    BLECharacteristic::PROPERTY_NOTIFY
  );
  pStatusCharacteristic->addDescriptor(new BLE2902());
  pStatusCharacteristic->setValue("LOCKED");

  pService->start();

  BLEAdvertising *pAdvertising = BLEDevice::getAdvertising();
  pAdvertising->addServiceUUID(SERVICE_UUID);
  pAdvertising->start();

  Serial.println("BLE ready. Device name: ESP32_Lock");
}

void loop() {
   if (waitingToRelock) {
    bool fiveSecondsPassed = millis() - unlockTime >= SERVO_DELAY;

    if (fiveSecondsPassed && doorIsClosed()) {
      delay(1000);
      lockDoor();
      waitingToRelock = false;
    }
  }

  delay(50);
}