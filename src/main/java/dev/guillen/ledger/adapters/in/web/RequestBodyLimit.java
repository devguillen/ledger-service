package dev.guillen.ledger.adapters.in.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Refuses request bodies larger than {@code ledger.http.max-request-body} (64 KB by default) with
 * 413. Every body the API accepts is a few hundred bytes; without a limit, any customer could make
 * the service buffer and parse megabytes per request.
 *
 * <p>A declared {@code Content-Length} over the limit is refused before anything is read. A body
 * without one (chunked) is counted while it is read, and reading past the limit fails with {@link
 * ContentTooLargeException}, which {@link ApiExceptionHandler} (or this filter, for a reader
 * further down the chain) answers with the same 413. Runs after the observation filter, so the
 * problem carries a trace id, and before Spring Security.
 *
 * <p>Multipart and form parsing would read the body inside the servlet container, past this
 * counting, so both are switched off (the API reads JSON only), and the container's own limits
 * equal this one (see {@code application.yml}).
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 100)
class RequestBodyLimit extends OncePerRequestFilter {

  private final long limitBytes;
  private final ProblemResponseWriter problems;

  RequestBodyLimit(
      @Value("${ledger.http.max-request-body:64KB}") DataSize limit,
      ProblemResponseWriter problems) {
    this.limitBytes = limit.toBytes();
    this.problems = problems;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    long declared = request.getContentLengthLong();
    if (declared > limitBytes) {
      problems.write(
          response,
          HttpStatus.CONTENT_TOO_LARGE,
          ContentTooLargeException.CODE,
          new ContentTooLargeException(limitBytes).getMessage());
      return;
    }
    // The servlet container never delivers more than a declared length, so only bodies without
    // one need counting.
    try {
      chain.doFilter(declared < 0 ? new LimitedRequest(request, limitBytes) : request, response);
    } catch (IOException | ServletException | RuntimeException e) {
      // Spring MVC answers this itself; a filter further down the chain that read the body would
      // otherwise let it escape as a 500.
      ContentTooLargeException tooLarge = findTooLarge(e);
      if (tooLarge == null || response.isCommitted()) {
        throw e;
      }
      response.resetBuffer();
      problems.write(
          response,
          HttpStatus.CONTENT_TOO_LARGE,
          ContentTooLargeException.CODE,
          tooLarge.getMessage());
    }
  }

  private static ContentTooLargeException findTooLarge(Throwable failure) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      if (cause instanceof ContentTooLargeException tooLarge) {
        return tooLarge;
      }
    }
    return null;
  }

  private static final class LimitedRequest extends HttpServletRequestWrapper {

    private final long limitBytes;
    private ServletInputStream body;

    LimitedRequest(HttpServletRequest request, long limitBytes) {
      super(request);
      this.limitBytes = limitBytes;
    }

    @Override
    public ServletInputStream getInputStream() throws IOException {
      if (body == null) {
        body = new LimitedInputStream(super.getInputStream(), limitBytes);
      }
      return body;
    }

    @Override
    public BufferedReader getReader() throws IOException {
      String encoding = getCharacterEncoding();
      Charset charset = encoding == null ? StandardCharsets.UTF_8 : Charset.forName(encoding);
      return new BufferedReader(new InputStreamReader(getInputStream(), charset));
    }
  }

  private static final class LimitedInputStream extends ServletInputStream {

    private final ServletInputStream delegate;
    private final long limitBytes;
    private long read;

    LimitedInputStream(ServletInputStream delegate, long limitBytes) {
      this.delegate = delegate;
      this.limitBytes = limitBytes;
    }

    @Override
    public int read() throws IOException {
      int next = delegate.read();
      if (next >= 0) {
        count(1);
      }
      return next;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
      int count = delegate.read(buffer, offset, length);
      if (count > 0) {
        count(count);
      }
      return count;
    }

    private void count(int bytes) throws ContentTooLargeException {
      read += bytes;
      if (read > limitBytes) {
        throw new ContentTooLargeException(limitBytes);
      }
    }

    @Override
    public boolean isFinished() {
      return delegate.isFinished();
    }

    @Override
    public boolean isReady() {
      return delegate.isReady();
    }

    @Override
    public void setReadListener(ReadListener listener) {
      delegate.setReadListener(listener);
    }
  }
}
