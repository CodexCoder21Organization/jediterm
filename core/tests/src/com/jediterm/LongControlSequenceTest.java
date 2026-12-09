package com.jediterm;

import com.jediterm.util.TestSession;
import com.jediterm.terminal.ArrayTerminalDataStream;
import com.jediterm.terminal.TerminalColor;
import com.jediterm.terminal.TerminalDataStream;
import com.jediterm.terminal.emulator.JediEmulator;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

import static org.junit.Assert.*;

public class LongControlSequenceTest {
  @Test
  public void longParameterListsLeaveFollowingTextAndControlsReadable() throws Exception {
    StringBuilder failures = new StringBuilder();
    for (int count : new int[]{1023, 1024, 1025, 1200, 4094, 4095, 4096, 16384, 131071, 131072, 262144}) {
      StringBuilder parameters = new StringBuilder();
      for (int i = 0; i < count; i++) parameters.append(':');
      check(parameters.toString(), "colons=" + count, failures);
    }
    for (char flag : new char[]{'!', '?', '>'}) {
      StringBuilder parameters = new StringBuilder().append(flag);
      for (int i = 0; i < 300; i++) parameters.append("12345;:");
      check(parameters.toString(), "mixed flag=" + flag, failures);
    }
    assertEquals("Every parameter shape must parse without an exception and render later output", "", failures.toString());
  }

  @Test
  public void controlsAtTheStorageLimitAreCompleteAndLargerControlsAreIgnored() throws Exception {
    for (int size : new int[]{131071, 131072, 131073, 262144}) {
      TestSession session = new TestSession(80, 24);
      session.process("\u001b[31m");
      // Separators, then "32" and the final character: size characters after ESC [, every one of them stored.
      // Separators are not replayed as text, so the screen shows only the following text.
      String separators = ";".repeat(size - 3);
      session.process("\u001b[" + separators + "32mtail");
      assertEquals("The whole control, including its final character, must fit: size=" + size,
        TerminalColor.index(size <= 131072 ? 2 : 1), session.getCurrentStyle().getForeground());
      assertEquals("size=" + size, "tail", session.getTerminalTextBuffer().getScreenLines().trim());
    }
  }

  @Test
  public void leadingZerosOfALongParameterAreNotStored() throws Exception {
    for (int zeros : new int[]{4096, 128 * 1024}) {
      TestSession session = new TestSession(80, 24);
      session.process("\u001b[31m\u001b[" + "0".repeat(zeros) + "32m\u001b[" + "0".repeat(zeros) + "5Gready");
      assertEquals("Leading zeros must not use the storage: zeros=" + zeros, TerminalColor.index(2),
        session.getCurrentStyle().getForeground());
      assertEquals("zeros=" + zeros, "    ready", session.getTerminalTextBuffer().getScreenLines().stripTrailing());
    }
  }

  @Test
  public void longParameterListsEndAtEveryFinalCharacter() throws Exception {
    String parameters = ":".repeat(131072);
    for (char finalCharacter = 0x40; finalCharacter <= 0x7E; finalCharacter++) {
      TestSession session = new TestSession(80, 24);
      session.process("\u001b[31mhead\u001b[" + parameters + finalCharacter + "tail");
      assertEquals("final=" + finalCharacter, "headtail", session.getTerminalTextBuffer().getScreenLines().trim());
      assertEquals("The unsupported control must leave the style unchanged", TerminalColor.index(1),
        session.getCurrentStyle().getForeground());
      session.process("\u001b[2J\u001b[Htail\u001b[2DOK");
      assertEquals("final=" + finalCharacter, "taOK", session.getTerminalTextBuffer().getScreenLines().trim());
    }
  }

  @Test
  public void unsupportedNumbersWithoutReorderingLeaveFollowingTextReadable() throws Exception {
    for (String number : new String[]{"2147483648", "4294967295", "999999999999999999999999"}) {
      TestSession session = new TestSession(80, 24);
      session.process("\u001b[31m\u001b[32;" + number + "mtail");
      assertEquals("The unsupported control must leave the style unchanged", TerminalColor.index(1),
        session.getCurrentStyle().getForeground());
      assertEquals("tail", session.getTerminalTextBuffer().getScreenLines().trim());
    }
  }

  @Test
  public void numericParameterListsUpToTheStorageAreApplied() throws Exception {
    // 4,100 characters: set red, set bold 2,046 times, then set green. The final green must apply.
    TestSession counted = new TestSession(80, 24);
    counted.process("\u001b[31;" + "1;".repeat(2046) + "32mready");
    assertEquals("A 4,100-character SGR must apply its final green foreground", TerminalColor.index(2),
      counted.getCurrentStyle().getForeground());
    assertEquals("ready", counted.getTerminalTextBuffer().getScreenLines().trim());
    // "31;" + "1;" * k + "32m" stores 2k + 6 characters after ESC [.
    for (int k : new int[]{65532, 65533, 65534}) {
      int stored = 2 * k + 6;
      TestSession session = new TestSession(80, 24);
      session.process("\u001b[33m\u001b[31;" + "1;".repeat(k) + "32mready");
      assertEquals("stored=" + stored, TerminalColor.index(stored <= 131072 ? 2 : 3),
        session.getCurrentStyle().getForeground());
      assertEquals("stored=" + stored, "ready", session.getTerminalTextBuffer().getScreenLines().trim());
    }
  }

  @Test
  public void remoteResizesAreLimitedToTheMaximumTerminalSize() throws Exception {
    TestSession inRange = new TestSession(80, 24);
    inRange.process("\u001b[8;30;100tX");
    assertEquals(100, inRange.getTerminal().getTerminalWidth());
    assertEquals(30, inRange.getTerminal().getTerminalHeight());
    TestSession maximum = new TestSession(80, 24);
    maximum.process("\u001b[8;1000;1000t");
    assertEquals(1000, maximum.getTerminal().getTerminalWidth());
    assertEquals(1000, maximum.getTerminal().getTerminalHeight());
    for (String size : new String[]{"24;1001", "1001;80"}) {
      TestSession session = new TestSession(80, 24);
      session.process("\u001b[8;" + size + "tX");
      assertEquals("size=" + size, 80, session.getTerminal().getTerminalWidth());
      assertEquals("size=" + size, 24, session.getTerminal().getTerminalHeight());
      assertEquals("size=" + size, "X", session.getTerminalTextBuffer().getScreenLines().trim());
    }
  }

  @Test
  public void aHugeRemoteResizeUsesBoundedMemory() throws Exception {
    checkChild("resize");
  }

  @Test
  public void veryLargeStreamedParametersUseBoundedMemory() throws Exception {
    checkChild("stream");
  }

  @Test
  public void overflowingNumbersDoNotReplayTheControlForever() throws Exception {
    checkChild("overflow");
  }

  private static void checkChild(String scenario) throws Exception {
    String classpath = System.getProperty("jediterm.test.runtimeClasspath", System.getProperty("java.class.path"));
    Process child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
      "-Xmx32m", "-cp", classpath, LongControlSequenceTest.class.getName(), scenario)
      .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.INHERIT).start();
    try {
      assertTrue("Controls must finish: " + scenario, child.waitFor(20, TimeUnit.SECONDS));
      assertEquals("The constrained child must render later text: " + scenario, 0, child.exitValue());
    }
    finally {
      child.destroyForcibly();
      assertTrue("The child must stop", child.waitFor(5, TimeUnit.SECONDS));
      child.getInputStream().close();
      child.getErrorStream().close();
      child.getOutputStream().close();
    }
  }

  public static void main(String[] args) throws Exception {
    if (args.length != 1) throw new IllegalArgumentException("Expected stream, overflow or resize scenario");
    if (args[0].equals("resize")) {
      TestSession session = new TestSession(80, 24);
      session.process("\u001b[8;4;1000000000tX");
      assertEquals("A one-billion-column request must leave the width unchanged", 80,
        session.getTerminal().getTerminalWidth());
      assertEquals(24, session.getTerminal().getTerminalHeight());
      assertEquals("X", session.getTerminalTextBuffer().getScreenLines().trim());
      return;
    }
    if (args[0].equals("overflow")) {
      TestSession boundary = new TestSession(80, 24);
      boundary.process("\u001b[31m\u001b[32;2147483647mmax");
      assertEquals("The largest signed integer must still allow the preceding valid argument",
        TerminalColor.index(2), boundary.getCurrentStyle().getForeground());
      assertEquals("max", boundary.getTerminalTextBuffer().getScreenLines().trim());
      for (String number : new String[]{"2147483648", "4294967295", "999999999999999999999999"}) {
        StringBuilder parameters = new StringBuilder(":");
        for (int i = 0; i < number.length(); i++) parameters.append(number.charAt(i));
        TestSession session = new TestSession(80, 24);
        session.process("\u001b[31m");
        session.process("\u001b[32;" + parameters + "m\u001b[2J\u001b[Htail\u001b[2DOK");
        assertEquals("An invalid number must ignore the whole control", TerminalColor.index(1),
          session.getCurrentStyle().getForeground());
        assertEquals("number=" + number, "taOK", session.getTerminalTextBuffer().getScreenLines().trim());
      }
      return;
    }
    for (String pattern : new String[]{":", "0", "1;", "1;:"}) {
      TestSession session = new TestSession(80, 24);
      Reader reader = new Reader() {
        private final String prefix = "\u001b[";
        private final String suffix = "m\u001b[2J\u001b[Htail\u001b[2DOK";
        private final int count = 16 * 1024 * 1024;
        private int position;

        @Override
        public int read(char[] target, int offset, int length) {
          int written = 0;
          while (written < length && position < prefix.length() + count + suffix.length()) {
            int parameterIndex = position - prefix.length();
            target[offset + written++] = position < prefix.length() ? prefix.charAt(position)
              : parameterIndex < count ? pattern.charAt(parameterIndex % pattern.length())
              : suffix.charAt(parameterIndex - count);
            position++;
          }
          return written == 0 ? -1 : written;
        }

        @Override
        public void close() { }
      };
      try (Reader source = reader) {
        ArrayTerminalDataStream stream = new ArrayTerminalDataStream(new char[256], 0, 0) {
          @Override
          public char getChar() throws IOException {
            if (myLength == 0) {
              myOffset = 0;
              myLength = source.read(myBuf, 0, myBuf.length);
              if (myLength < 0) {
                myLength = 0;
                throw new EOF();
              }
            }
            return super.getChar();
          }
        };
        JediEmulator emulator = new JediEmulator(stream, session.getTerminal());
        while (emulator.hasNext()) emulator.next();
      }
      assertEquals("pattern=" + pattern, "taOK", session.getTerminalTextBuffer().getScreenLines().trim());
    }
  }

  private static void check(String parameters, String description, StringBuilder failures) throws Exception {
    TestSession session = new TestSession(80, 24);
    try {
      String prefix = "head\u001b[" + parameters.substring(0, parameters.length() / 2);
      String suffix = parameters.substring(parameters.length() / 2) + "mtail";
      TerminalDataStream stream = new TerminalDataStream() {
        private ArrayTerminalDataStream current = new ArrayTerminalDataStream(prefix.toCharArray());
        private boolean secondRead;

        @Override
        public char getChar() throws IOException {
          if (current.isEmpty() && !secondRead) {
            current = new ArrayTerminalDataStream(suffix.toCharArray());
            secondRead = true;
          }
          return current.getChar();
        }

        @Override
        public void pushChar(char value) throws IOException { current.pushChar(value); }

        @Override
        public void pushBackBuffer(char[] data, int length) throws IOException { current.pushBackBuffer(data, length); }

        @Override
        public String readNonControlCharacters(int maxChars) throws IOException {
          return current.readNonControlCharacters(maxChars);
        }

        @Override
        public boolean isEmpty() { return secondRead && current.isEmpty(); }
      };
      JediEmulator emulator = new JediEmulator(stream, session.getTerminal());
      while (emulator.hasNext()) emulator.next();
      assertTrue(description + " must render text immediately after the final character",
        session.getTerminalTextBuffer().getScreenLines().trim().endsWith("tail"));
      if (parameters.length() + 1 > 131072) {
        assertEquals(description + " must discard the whole oversized control", "headtail",
          session.getTerminalTextBuffer().getScreenLines().trim());
      }
      session.process("\u001b[2J\u001b[Htail\u001b[2DOK");
      assertEquals(description, "taOK", session.getTerminalTextBuffer().getScreenLines().trim());
    }
    catch (RuntimeException | AssertionError failure) {
      failures.append(description).append(": ").append(failure).append('\n');
      failure.printStackTrace();
    }
  }
}
