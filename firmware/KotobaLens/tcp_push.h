// Keeps a connection moving on a radio link that loses packets.
//
// The network library (lwIP) is built with room for only 4 packets on their way per connection, and it is slow to
// notice a lost one: with so few on their way there is often nothing left to tell it, so it waits for a timer of a
// second or more, and then starts again with one packet. With Wi-Fi and Bluetooth sharing one antenna a few packets in a
// hundred get lost, and most of the time then goes into waiting: 5% lost made a download 15 times slower.
//
// This looks at each connection every 10 ms instead. It allows more packets on their way, as many as there is memory
// for; sends a packet again after about one and a half times as long as answers take; and doesn't slow down after a
// loss: there is one hop between the clip and the phone, and nobody else's traffic to make room for.
#pragma once
#include "lwip/tcpip.h"
#include "lwip/priv/tcp_priv.h"
#include "push_room.h"

struct TcpPush {
  static const int MOST = 12;          // packets on their way (lwIP's queue takes 16 pieces)
  uint16_t port = 0;                   // the phone's; 0: not started
  bool opened = false, timing = false, lost = false;
  uint8_t tries = 0;
  uint32_t ack = 0, ackAt = 0;         // how far the phone has it, and since when
  uint32_t mark = 0, markAt = 0;       // the packet whose answer is being timed
  uint32_t mend = 0;                   // a loss was found: everything before this may have more holes
  uint32_t rtt = 60;                   // ms until an answer comes
  uint32_t again = 0;                  // packets sent again

  void start(uint16_t phonePort) { *this = TcpPush(); port = phonePort; }

  // Call with the TCP/IP core locked. True: nothing is on its way or waiting any more (or the connection is gone).
  bool step(uint16_t myPort, uint32_t now, int packets) {
    tcp_pcb *p = tcp_active_pcbs;
    while (p && !(p->local_port == myPort && p->remote_port == port)) p = p->next;
    if (!p) return true;
    if (!opened) { opened = true; p->snd_buf += MOST * TCP_MSS - TCP_SND_BUF; ack = p->lastack; ackAt = now; }
    p->cwnd = packets * TCP_MSS;
    if (timing && (int32_t)(p->lastack - mark) >= 0) { rtt = (rtt * 3 + (now - markAt)) / 4; timing = false; }
    bool moved = p->lastack != ack;
    if (moved) { ack = p->lastack; tries = 0; }
    if (moved || !p->unacked) ackAt = now;
    if (lost && (int32_t)(ack - mend) >= 0) lost = false;
    uint32_t wait = rtt + rtt / 2 + 20;
    if (wait > 600) wait = 600;
    // (after 6 tries the connection is really stuck: lwIP's own, slower timer takes over)
    if (p->unacked && tries < 6 && ((lost && moved) || now - ackAt > wait)) {
      uint8_t n = p->nrtx;
      if (tcp_rexmit(p) == ERR_OK) { p->nrtx = n; again++; }       // (not one of lwIP's own tries, which end the connection)
      if (!lost) { lost = true; mend = p->snd_nxt; }
      tries++; ackAt = now; timing = false;
    }
    if (p->unsent) tcp_output(p);                                  // (also what the driver had no memory for last time)
    if (!timing && !lost && p->unacked) { mark = p->snd_nxt; markAt = now; timing = true; }
    return !p->unacked && !p->unsent;
  }
};
