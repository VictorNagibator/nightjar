package dev.nightjar.user;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;

import com.google.zxing.WriterException;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import com.google.zxing.qrcode.encoder.ByteMatrix;
import com.google.zxing.qrcode.encoder.Encoder;

/** Draws QR codes here, so that what they say, such as a secret, goes to no other service. */
final class QrCode {

	/** The blank margin that scanners need, in modules. */
	private static final int MARGIN = 4;

	private QrCode() {
	}

	/** @return an SVG image as a data URI */
	static String dataUri(String text) {
		ByteMatrix modules;
		try {
			modules = Encoder.encode(text, ErrorCorrectionLevel.M).getMatrix();
		}
		catch (WriterException ex) {
			throw new IllegalArgumentException("Too long for a QR code", ex);
		}
		var path = new StringBuilder();
		for (int y = 0; y < modules.getHeight(); y++) {
			for (int x = 0; x < modules.getWidth(); x++) {
				if (modules.get(x, y) == 1) {
					path.append(String.format(Locale.ROOT, "M%d %dh1v1h-1z", x + MARGIN, y + MARGIN));
				}
			}
		}
		int size = modules.getWidth() + 2 * MARGIN;
		String svg = String.format(Locale.ROOT, """
				<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 %1$d %1$d" shape-rendering="crispEdges">\
				<path fill="#fff" d="M0 0h%1$dv%1$dH0z"/><path d="%2$s"/></svg>""", size, path);
		return "data:image/svg+xml;base64," + Base64.getEncoder().encodeToString(svg.getBytes(StandardCharsets.UTF_8));
	}

}
