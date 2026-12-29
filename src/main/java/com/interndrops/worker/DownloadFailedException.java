package com.interndrops.worker;

/** A temporary failure that may only affect plain downloads: some sites stall or answer 5xx to anything but a browser. */
public class DownloadFailedException extends TransientFailureException {

	public DownloadFailedException(String message) {
		super(message, null);
	}
}
