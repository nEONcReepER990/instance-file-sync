package com.instancesync.drive;

public class DriveException extends Exception {
    private final int statusCode;

    public DriveException(String message) {
        this(message, -1, null);
    }

    public DriveException(String message, int statusCode) {
        this(message, statusCode, null);
    }

    public DriveException(String message, Throwable cause) {
        this(message, -1, cause);
    }

    public DriveException(String message, int statusCode, Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
    }

    public int getStatusCode() {
        return statusCode;
    }
}
