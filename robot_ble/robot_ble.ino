/*
  Robot + BLE remote - Arduino Nano + TB6612FNG + BLE module
  - Button on D3: start / stop the forward-back loop (as before)
  - Phone app (BLE): drive by hand, start/stop the loop, change speed

  BLE module wiring:
    VCC -> Nano 5V
    GND -> GND
    TXD -> Nano D2
    RXD <- Nano D4 (through a 1k resistor, with a 2k resistor from RXD to GND)

  Commands the app sends (one letter each):
    F forward, B back, L turn left, R turn right   (repeated while you hold the button)
    S stop driving by hand
    A start the forward/back loop, X stop everything
    V150 + newline: set the speed (40-255)

  Upload with: Tools > Board > Arduino Nano, Processor > ATmega328P (Old Bootloader)
  Unplug the module's TXD wire if uploading fails.
  Uses SoftwareSerial, which comes with the Arduino IDE (nothing to install).
*/
#include <SoftwareSerial.h>

SoftwareSerial bt(2, 4);   // RX = D2 (from module TXD), TX = D4 (to module RXD)

// Left motor (AO1/AO2)
const int PWMA = 5;
const int AIN1 = 7;
const int AIN2 = 8;
// Right motor (BO1/BO2)
const int PWMB = 6;
const int BIN1 = 10;
const int BIN2 = 11;
const int STBY = 9;

const int BUTTON = 3;
const int LED    = 13;

int SPEED = 150;            // the app can change this
const int LEFT_ADJ  = 0;
const int RIGHT_ADJ = -10;  // your straight-line setting

const unsigned long MOVE_MS  = 2000;
const unsigned long PAUSE_MS = 1000;
const unsigned long MANUAL_TIMEOUT = 400;   // stop if the app goes quiet

// What the robot is doing
bool autoMode = false;
int step = 0;                  // 0 forward, 1 stop, 2 back, 3 stop
unsigned long stepStart = 0;
char manual = 0;               // 'F','B','L','R' or 0
unsigned long lastManual = 0;

// button
int lastReading = HIGH, buttonState = HIGH;
unsigned long lastChange = 0;

// speed command being typed ("V150\n")
bool readingSpeed = false;
int newSpeed = 0;

void motor(int pwm, int in1, int in2, int speed) {
  speed = constrain(speed, -255, 255);
  digitalWrite(in1, speed > 0 ? HIGH : LOW);
  digitalWrite(in2, speed < 0 ? HIGH : LOW);
  analogWrite(pwm, abs(speed));
}

void drive(int left, int right) {
  motor(PWMA, AIN1, AIN2, left);
  motor(PWMB, BIN1, BIN2, right);
}

void driveDir(int dir) {   // 1 forward, -1 back, 0 stop
  drive((SPEED + LEFT_ADJ) * dir, (SPEED + RIGHT_ADJ) * dir);
}

void startStep(int s) {
  step = s;
  stepStart = millis();
  if (step == 0)      driveDir(1);
  else if (step == 2) driveDir(-1);
  else                driveDir(0);
}

void stopAll() {
  autoMode = false;
  manual = 0;
  driveDir(0);
  digitalWrite(LED, LOW);
}

void startAuto() {
  manual = 0;
  autoMode = true;
  digitalWrite(LED, HIGH);
  startStep(0);
}

void applyManual(char c) {
  int turn = SPEED * 7 / 10;
  if (c == 'F')      driveDir(1);
  else if (c == 'B') driveDir(-1);
  else if (c == 'L') drive(-turn, turn);
  else if (c == 'R') drive(turn, -turn);
}

void handleChar(char c) {
  if (readingSpeed) {
    if (c >= '0' && c <= '9') { newSpeed = newSpeed * 10 + (c - '0'); return; }
    SPEED = constrain(newSpeed, 40, 255);
    readingSpeed = false;
    if (c == '\n' || c == '\r') return;   // end of the speed command
  }
  switch (c) {
    case 'F': case 'B': case 'L': case 'R':
      if (autoMode) { autoMode = false; digitalWrite(LED, LOW); }
      if (c != manual) applyManual(c);
      manual = c;
      lastManual = millis();
      break;
    case 'S':
      manual = 0;
      if (!autoMode) driveDir(0);
      break;
    case 'A': startAuto(); break;
    case 'X': stopAll();   break;
    case 'V': readingSpeed = true; newSpeed = 0; break;
    default: break;   // ignore anything else
  }
}

bool buttonPressed() {
  int reading = digitalRead(BUTTON);
  if (reading != lastReading) lastChange = millis();
  lastReading = reading;
  if (millis() - lastChange > 40 && reading != buttonState) {
    buttonState = reading;
    if (buttonState == LOW) return true;
  }
  return false;
}

void setup() {
  pinMode(PWMA, OUTPUT); pinMode(AIN1, OUTPUT); pinMode(AIN2, OUTPUT);
  pinMode(PWMB, OUTPUT); pinMode(BIN1, OUTPUT); pinMode(BIN2, OUTPUT);
  pinMode(STBY, OUTPUT);
  pinMode(LED, OUTPUT);
  pinMode(BUTTON, INPUT_PULLUP);
  digitalWrite(STBY, HIGH);
  driveDir(0);
  bt.begin(9600);   // most BLE modules start at 9600
}

void loop() {
  // Phone commands
  while (bt.available()) handleChar((char)bt.read());

  // Button: start / stop the loop
  if (buttonPressed()) {
    if (autoMode) stopAll();
    else          startAuto();
  }

  // Driving by hand: stop if the app stops sending (released, or connection lost)
  if (manual && millis() - lastManual > MANUAL_TIMEOUT) {
    manual = 0;
    driveDir(0);
  }

  // Forward / back loop
  if (autoMode) {
    unsigned long limit = (step == 0 || step == 2) ? MOVE_MS : PAUSE_MS;
    if (millis() - stepStart >= limit) startStep((step + 1) % 4);
  }
}
