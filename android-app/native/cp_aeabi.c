/* Freestanding 32-bit ARM runtime helpers (armv7a only — avoids libgcc dependency). */
#ifdef __arm__
unsigned __aeabi_uidiv(unsigned n, unsigned d) {
    if (d == 0u) return 0u;
    unsigned q = 0u, r = 0u;
    for (int i = 31; i >= 0; i--) {
        r = (r << 1) | ((n >> i) & 1u);
        if (r >= d) {
            r -= d;
            q |= (1u << i);
        }
    }
    return q;
}

int __aeabi_idiv(int n, int d) {
    if (d == 0) return 0;
    int neg = (n < 0) ^ (d < 0);
    unsigned un = n < 0 ? (unsigned)(-n) : (unsigned)n;
    unsigned ud = d < 0 ? (unsigned)(-d) : (unsigned)d;
    unsigned q = __aeabi_uidiv(un, ud);
    return neg ? -(int)q : (int)q;
}
#endif
