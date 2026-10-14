package dev.guillen.ledger.adapters.in.web;

import java.io.IOException;

/** The request body is larger than the service accepts ({@code ledger.http.max-request-body}). */
final class ContentTooLargeException extends IOException {

  static final String CODE = "CONTENT_TOO_LARGE";

  ContentTooLargeException(long limitBytes) {
    super("The request body exceeds the limit of " + limitBytes + " bytes");
  }
}
