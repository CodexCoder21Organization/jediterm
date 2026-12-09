package com.jediterm.terminal.emulator;

import com.jediterm.core.util.Ascii;
import com.jediterm.terminal.TerminalDataStream;
import com.jediterm.terminal.util.CharUtils;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.util.ArrayList;

public class ControlSequence {
  /**
   * The longest control sequence, counted from the character after {@code ESC [} up to and including its final
   * character, whose parameters are collected. A longer sequence is still read up to its final character, so the
   * text after it renders, but it is not applied.
   */
  static final int MAX_SEQUENCE_LENGTH = 4096;

  private int myArgc;

  private int[] myArgv;

  private char myFinalChar;

  private ArrayList<Character> myUnhandledChars;

  private boolean myStartsWithExclamationMark = false; // true when CSI !
  private boolean myStartsWithQuestionMark = false; // true when CSI ?
  private boolean myStartsWithMoreMark = false; // true when CSI >

  // true when the sequence is longer than MAX_SEQUENCE_LENGTH or a parameter does not fit into an int
  private boolean myUnsupported = false;

  private final StringBuilder mySequenceString = new StringBuilder();


  ControlSequence(final TerminalDataStream channel) throws IOException {
    myArgv = new int[5];
    myArgc = 0;

    readControlSequence(channel);
  }

  private void readControlSequence(final TerminalDataStream channel) throws IOException {
    myArgc = 0;
    // Read integer arguments
    int digit = 0;
    int seenDigit = 0;
    int pos = -1;

    while (true) {
      final char b = channel.getChar();
      pos++;
      if (pos >= MAX_SEQUENCE_LENGTH) {
        // The parameter list is longer than the storage for a control sequence: stop collecting it and consume
        // the rest of the sequence, so that it is ignored as a whole and the text after its final character renders.
        myUnsupported = true;
        if (isFinalChar(b)) {
          myFinalChar = b;
        }
        else {
          skipToFinalChar(channel);
        }
        break;
      }
      mySequenceString.append(b);
      if (b == '!' && pos == 0) {
        myStartsWithExclamationMark = true;
      }
      else if (b == '?' && pos == 0) {
        myStartsWithQuestionMark = true;
      }
      else if (b == '>' && pos == 0) {
        myStartsWithMoreMark = true;
      }
      else if (b == ';') {
        if (digit > 0) {
          myArgc++;
          if (myArgc == myArgv.length) {
            int[] replacement = new int[myArgv.length * 2];
            System.arraycopy(myArgv, 0, replacement, 0, myArgv.length);
            myArgv = replacement;
          }
          myArgv[myArgc] = 0;
          digit = 0;
        }
      }
      else if ('0' <= b && b <= '9') {
        int value = myArgv[myArgc];
        if (value > (Integer.MAX_VALUE - (b - '0')) / 10) {
          // A parameter that does not fit into an int cannot be applied or replayed faithfully: ignore the control.
          myUnsupported = true;
        }
        else {
          myArgv[myArgc] = value * 10 + b - '0';
        }
        digit++;
        seenDigit = 1;
      }
      else if (':' <= b && b <= '?') {
        addUnhandled(b);
      }
      else if (isFinalChar(b)) {
        myFinalChar = b;
        break;
      }
      else {
        addUnhandled(b);
      }
    }
    myArgc += seenDigit;
  }

  private static boolean isFinalChar(char b) {
    return 0x40 <= b && b <= 0x7E;
  }

  private void skipToFinalChar(final TerminalDataStream channel) throws IOException {
    while (true) {
      final char b = channel.getChar();
      if (isFinalChar(b)) {
        myFinalChar = b;
        return;
      }
    }
  }

  /**
   * @return true when the sequence cannot be applied: its parameter list is longer than {@link #MAX_SEQUENCE_LENGTH}
   * or one of its parameters does not fit into an int. Such a sequence has been read up to its final character.
   */
  public boolean isUnsupported() {
    return myUnsupported;
  }

  private void addUnhandled(final char b) {
    if (myUnhandledChars == null) {
      myUnhandledChars = new ArrayList<>();
    }
    myUnhandledChars.add(b);
  }

  public boolean pushBackReordered(final TerminalDataStream channel) throws IOException {
    if (myUnhandledChars == null || myUnsupported) return false;
    // At most MAX_SEQUENCE_LENGTH characters were collected and every parameter fits into an int, so the reordered
    // sequence is no longer than the collected one plus the ESC [ prefix.
    final StringBuilder sb = new StringBuilder(mySequenceString.length() + 2);
    for (final char b : myUnhandledChars) {
      sb.append(b);
    }
    sb.append((char)Ascii.ESC);
    sb.append('[');

    if (myStartsWithExclamationMark) {
      sb.append('!');
    }
    if (myStartsWithQuestionMark) {
      sb.append('?');
    }

    if (myStartsWithMoreMark) {
      sb.append('>');
    }

    for (int argi = 0; argi < myArgc; argi++) {
      if (argi != 0) sb.append(';');
      sb.append(myArgv[argi]);
    }
    sb.append(myFinalChar);
    final char[] bytes = sb.toString().toCharArray();
    channel.pushBackBuffer(bytes, bytes.length);
    return true;
  }

  int getCount() {
    return myArgc;
  }

  final int getArg(final int index, final int defaultValue) {
    if (index >= myArgc) {
      return defaultValue;
    }
    return myArgv[index];
  }

  private void appendToBuffer(final StringBuilder sb) {
    sb.append("ESC[");

    if (myStartsWithExclamationMark) {
      sb.append("!");
    }
    if (myStartsWithQuestionMark) {
      sb.append("?");
    }
    if (myStartsWithMoreMark) {
      sb.append(">");
    }

    String sep = "";
    for (int i = 0; i < myArgc; i++) {
      sb.append(sep);
      sb.append(myArgv[i]);
      sep = ";";
    }
    sb.append(myFinalChar);

    if (myUnhandledChars != null) {
      sb.append(" Unhandled:");
      CharUtils.CharacterType last = CharUtils.CharacterType.NONE;
      for (final char b : myUnhandledChars) {
        last = CharUtils.appendChar(sb, last, b);
      }
    }
  }

  @Override
  public String toString() {
    StringBuilder sb = new StringBuilder();
    appendToBuffer(sb);
    return sb.toString();
  }

  public char getFinalChar() {
    return myFinalChar;
  }

  public boolean startsWithExclamationMark() {
    return myStartsWithExclamationMark;
  }

  public boolean startsWithQuestionMark() {
    return myStartsWithQuestionMark;
  }

  public boolean startsWithMoreMark() {
    return myStartsWithMoreMark;
  }

  public @NotNull String getDebugInfo() {
    StringBuilder sb = new StringBuilder();
    sb.append("parsed: ");
    appendToBuffer(sb);
    sb.append(", raw: ESC[");
    sb.append(mySequenceString);
    return sb.toString();
  }
}