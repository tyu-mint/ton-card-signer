package tonwallet;

// Adapted from Monoid (MIT), Copyright (c) 2025 vilicvane.
public final class TonUtils {

  public static void reverse(byte[] buffer, short offset, short length) {
    for (short index = 0; index < (short) (length / 2); index++) {
      short left = (short) (offset + index);
      short right = (short) (offset + length - index - 1);
      byte value = buffer[left];
      buffer[left] = buffer[right];
      buffer[right] = value;
    }
  }

  public static boolean isZero(byte[] buffer) {
    for (short index = 0; index < buffer.length; index++) {
      if (buffer[index] != 0) {
        return false;
      }
    }
    return true;
  }
}
