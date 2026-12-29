package io.nayuki.qrcodegen;

/** Thrown when data does not fit in a QR Code symbol. */
public class DataTooLongException extends IllegalArgumentException {
    public DataTooLongException(String msg) { super(msg); }
}
