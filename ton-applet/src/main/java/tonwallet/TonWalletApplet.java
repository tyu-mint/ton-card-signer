package tonwallet;

import javacard.framework.APDU;
import javacard.framework.Applet;
import javacard.framework.ISO7816;
import javacard.framework.ISOException;
import javacard.framework.JCSystem;
import javacard.framework.OwnerPIN;
import javacard.framework.Util;
import javacard.security.RandomData;

/**
 * Minimal TON wallet applet for JCOP4 J3R180 (no hardware Ed25519).
 *
 * Software Ed25519 adapted from Monoid / JCEd25519 / JCMathLib (all MIT,
 * see third-party/). Point multiplication reuses the card's native EC
 * XY-ECDH on the Wei25519 curve; modular arithmetic reuses RSA NOPAD.
 *
 * CLA = 0x80. Commands (see README for full table):
 *   INS 0x01 GET_INFO      -> version(1) state(1) pinTriesLeft(1)
 *   INS 0x02 SET_PIN       data = PIN (4-8 bytes), only before PIN set
 *   INS 0x03 VERIFY_PIN    data = PIN
 *   INS 0x04 CHANGE_PIN    data = oldLen(1) old new ; requires verified
 *   INS 0x10 GENERATE_KEY  requires verified; returns public key (32)
 *   INS 0x11 IMPORT_KEY    data = 32-byte seed; requires verified; returns pubkey
 *   INS 0x12 GET_PUBLIC_KEY -> public key (32), no PIN needed
 *   INS 0x20 SIGN          data = 32-byte hash; requires verified; returns sig (64)
 *   INS 0x30 RESET         requires verified; wipes key and PIN
 *
 * State: 0 = no PIN, 1 = PIN set no key, 2 = ready.
 * PIN wrong 5 times -> OwnerPIN blocks permanently (applet must be
 * reinstalled / RESET impossible); this is intentional.
 */
public class TonWalletApplet extends Applet {

  private static final byte CLA = (byte) 0x80;
  private static final byte INS_GET_INFO = 0x01;
  private static final byte INS_SET_PIN = 0x02;
  private static final byte INS_VERIFY_PIN = 0x03;
  private static final byte INS_CHANGE_PIN = 0x04;
  private static final byte INS_GENERATE_KEY = 0x10;
  private static final byte INS_IMPORT_KEY = 0x11;
  private static final byte INS_GET_PUBLIC_KEY = 0x12;
  private static final byte INS_SIGN = 0x20;
  private static final byte INS_RESET = 0x30;

  private static final byte VERSION = 0x01;
  private static final byte PIN_MAX_TRIES = 5;
  private static final byte PIN_MIN_LEN = 4;
  private static final byte PIN_MAX_LEN = 8;

  private final OwnerPIN pin;
  private final CurveED25519 curve;
  private final RandomData random;
  private final byte[] seed = new byte[32];
  private final byte[] publicKey = new byte[32];
  private boolean pinSet;
  private boolean keySet;

  private TonWalletApplet() {
    pin = new OwnerPIN(PIN_MAX_TRIES, PIN_MAX_LEN);
    curve = new CurveED25519();
    random = RandomData.getInstance(RandomData.ALG_SECURE_RANDOM);
    LibMath.init();
  }

  public static void install(byte[] bArray, short bOffset, byte bLength) {
    new TonWalletApplet().register();
  }

  public void deselect() {
    pin.reset();
    curve.clear();
  }

  public void process(APDU apdu) {
    byte[] buf = apdu.getBuffer();
    if (selectingApplet()) {
      return;
    }
    if (buf[ISO7816.OFFSET_CLA] != CLA) {
      ISOException.throwIt(ISO7816.SW_CLA_NOT_SUPPORTED);
    }
    short len = apdu.setIncomingAndReceive();
    short dataOff = apdu.getOffsetCdata();
    switch (buf[ISO7816.OFFSET_INS]) {
      case INS_GET_INFO:
        buf[0] = VERSION;
        buf[1] = (byte) (!pinSet ? 0 : (!keySet ? 1 : 2));
        buf[2] = pin.getTriesRemaining();
        apdu.setOutgoingAndSend((short) 0, (short) 3);
        break;
      case INS_SET_PIN:
        if (pinSet) {
          ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
        }
        checkPinLength(len);
        pin.update(buf, dataOff, (byte) len);
        pinSet = true;
        break;
      case INS_VERIFY_PIN:
        requirePinSet();
        checkPinLength(len);
        if (!pin.check(buf, dataOff, (byte) len)) {
          ISOException.throwIt((short) (0x63C0 | pin.getTriesRemaining()));
        }
        break;
      case INS_CHANGE_PIN: {
        requireVerified();
        if (len < 1) {
          ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        short oldLen = (short) (buf[dataOff] & 0xFF);
        short newLen = (short) (len - 1 - oldLen);
        checkPinLength(newLen);
        if (!pin.check(buf, (short) (dataOff + 1), (byte) oldLen)) {
          ISOException.throwIt((short) (0x63C0 | pin.getTriesRemaining()));
        }
        pin.update(buf, (short) (dataOff + 1 + oldLen), (byte) newLen);
        break;
      }
      case INS_GENERATE_KEY:
        requireVerified();
        random.generateData(seed, (short) 0, (short) 32);
        deriveAndStorePublicKey();
        sendPublicKey(apdu, buf);
        break;
      case INS_IMPORT_KEY:
        requireVerified();
        if (len != 32) {
          ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        Util.arrayCopy(buf, dataOff, seed, (short) 0, (short) 32);
        deriveAndStorePublicKey();
        sendPublicKey(apdu, buf);
        break;
      case INS_GET_PUBLIC_KEY:
        if (!keySet) {
          ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
        }
        sendPublicKey(apdu, buf);
        break;
      case INS_SIGN: {
        requireVerified();
        if (!keySet) {
          ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
        }
        if (len != 32) {
          ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        // Copy hash out of APDU buffer: signing uses it twice and the
        // output overlaps the buffer.
        byte[] hash = JCSystem.makeTransientByteArray((short) 32, JCSystem.CLEAR_ON_DESELECT);
        Util.arrayCopyNonAtomic(buf, dataOff, hash, (short) 0, (short) 32);
        ED25519Key key = curve.getSharedPrivateKey(seed, (short) 0);
        LibED25519.sign(curve, key, hash, (short) 0, (short) 32, buf, (short) 0);
        curve.clear();
        apdu.setOutgoingAndSend((short) 0, (short) 64);
        break;
      }
      case INS_RESET:
        requireVerified();
        JCSystem.beginTransaction();
        Util.arrayFillNonAtomic(seed, (short) 0, (short) 32, (byte) 0);
        Util.arrayFillNonAtomic(publicKey, (short) 0, (short) 32, (byte) 0);
        keySet = false;
        pinSet = false;
        JCSystem.commitTransaction();
        pin.resetAndUnblock();
        break;
      default:
        ISOException.throwIt(ISO7816.SW_INS_NOT_SUPPORTED);
    }
  }

  private void deriveAndStorePublicKey() {
    ED25519Key key = curve.getSharedPrivateKey(seed, (short) 0);
    curve.derivePublicKey(key, publicKey, (short) 0);
    curve.clear();
    keySet = true;
  }

  private void sendPublicKey(APDU apdu, byte[] buf) {
    Util.arrayCopyNonAtomic(publicKey, (short) 0, buf, (short) 0, (short) 32);
    apdu.setOutgoingAndSend((short) 0, (short) 32);
  }

  private void checkPinLength(short len) {
    if (len < PIN_MIN_LEN || len > PIN_MAX_LEN) {
      ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
    }
  }

  private void requirePinSet() {
    if (!pinSet) {
      ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
    }
  }

  private void requireVerified() {
    requirePinSet();
    if (!pin.isValidated()) {
      ISOException.throwIt(ISO7816.SW_SECURITY_STATUS_NOT_SATISFIED);
    }
  }
}
