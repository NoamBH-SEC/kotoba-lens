// Kotoba Lens clip firmware: lets a bad update roll back.
// Tell the Arduino core we confirm a new firmware ourselves (see the main loop: after CONFIRM_AFTER_MS with
// the phone connected), so a firmware that crashes before then goes back to the previous one.
// In a .cpp file because the Arduino tools' automatic prototypes for .ino files break extern "C".
extern "C" bool verifyRollbackLater() { return true; }
