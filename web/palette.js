// XENO "Deep Field" terminal palette — a 1:1 port of the Android app's
// TerminalColorScheme.kt so the web demo glows in the exact same language.
//   0-7   standard · 8-15 bright · 16-231 6x6x6 cube · 232-255 grayscale ramp
// plus the default foreground / background / cursor.
(function (global) {
  'use strict';

  function hex(r, g, b) {
    return '#' + [r, g, b].map(function (v) {
      return ('0' + (v & 0xff).toString(16)).slice(-2);
    }).join('');
  }

  var p = new Array(256);

  // 0-7 standard, tuned to XENO Deep Field.
  p[0] = '#0A1018'; // near-void black
  p[1] = '#FF6B8A'; // danger
  p[2] = '#5CF0A8'; // aurora green
  p[3] = '#FFCF6B'; // warn amber
  p[4] = '#4D9BFF'; // ion blue
  p[5] = '#B06BFF'; // plasma violet
  p[6] = '#34F5D6'; // signal teal
  p[7] = '#C7D6E2'; // dim text

  // 8-15 bright variants.
  p[8]  = '#3A4D60';
  p[9]  = '#FF8FA6';
  p[10] = '#8CF7C2';
  p[11] = '#FFE08A';
  p[12] = '#7FB4FF';
  p[13] = '#C99BFF';
  p[14] = '#6FFAE6';
  p[15] = '#EAF6FF';

  // 16-231: 6x6x6 colour cube.
  var steps = [0x00, 0x5F, 0x87, 0xAF, 0xD7, 0xFF];
  var i = 16;
  for (var r = 0; r < 6; r++)
    for (var g = 0; g < 6; g++)
      for (var b = 0; b < 6; b++)
        p[i++] = hex(steps[r], steps[g], steps[b]);

  // 232-255: grayscale ramp 0x08..0xEE step 10.
  for (var j = 0; j < 24; j++) {
    var v = 8 + j * 10;
    p[232 + j] = hex(v, v, v);
  }

  global.XENO_PALETTE = {
    colors: p,
    fg: '#D6FBF4',     // xenon glow
    bg: '#03060E',     // deep-field void
    cursor: '#34F5D6', // signal teal
    // Named accents reused by the shell / banner.
    signal: '#34F5D6', aurora: '#5CF0A8', plasma: '#B06BFF',
    ion: '#4D9BFF', ember: '#FF9B6B', xenon: '#D6FBF4',
    text2: '#7A98B4'
  };
})(window);
