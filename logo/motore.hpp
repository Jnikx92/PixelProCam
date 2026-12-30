// Piccolo motore 3D: segue i raggi di luce uno per uno (metalli satinati, vetri con trattamento antiriflesso, pelo vero).
#pragma once
#include <bits/stdc++.h>
#include <immintrin.h>
#include <omp.h>
using namespace std;
struct V { float x = 0, y = 0, z = 0; V() {} V(float a) : x(a), y(a), z(a) {} V(float a, float b, float c) : x(a), y(b), z(c) {} };
static inline V operator+(V a, V b) { return {a.x + b.x, a.y + b.y, a.z + b.z}; }
static inline V operator-(V a, V b) { return {a.x - b.x, a.y - b.y, a.z - b.z}; }
static inline V operator-(V a) { return {-a.x, -a.y, -a.z}; }
static inline V operator*(V a, V b) { return {a.x * b.x, a.y * b.y, a.z * b.z}; }
static inline V operator*(V a, float s) { return {a.x * s, a.y * s, a.z * s}; }
static inline V operator*(float s, V a) { return a * s; }
static inline V operator/(V a, float s) { return a * (1 / s); }
static inline void operator+=(V &a, V b) { a = a + b; }
static inline void operator*=(V &a, V b) { a = a * b; }
static inline float dot(V a, V b) { return a.x * b.x + a.y * b.y + a.z * b.z; }
static inline V cross(V a, V b) { return {a.y * b.z - a.z * b.y, a.z * b.x - a.x * b.z, a.x * b.y - a.y * b.x}; }
static inline float len(V a) { return sqrtf(dot(a, a)); }
static inline V norm(V a) { return a / max(len(a), 1e-20f); }
static inline float mx(V a) { return max(a.x, max(a.y, a.z)); }
static inline float lum(V a) { return .2126f * a.x + .7152f * a.y + .0722f * a.z; }
static inline V lerp(V a, V b, float t) { return a * (1 - t) + b * t; }
static inline float clampf(float a, float l, float h) { return a < l ? l : a > h ? h : a; }
static inline float smooth(float a, float b, float v) { float t = clampf((v - a) / (b - a), 0, 1); return t * t * (3 - 2 * t); }
static inline V hex(uint32_t h) { auto f = [](float c) { c /= 255; return c <= .04045f ? c / 12.92f : powf((c + .055f) / 1.055f, 2.4f); }; return {f(h >> 16 & 255), f(h >> 8 & 255), f(h & 255)}; }
struct Rng { uint64_t s; explicit Rng(uint64_t k = 1) { s = k * 0x9E3779B97F4A7C15ull + 0xD1B54A32D192ED03ull; u(); u(); }
  uint32_t u() { s = s * 6364136223846793005ull + 1442695040888963407ull; uint32_t x = ((s >> 18) ^ s) >> 27, r = s >> 59; return (x >> r) | (x << ((-r) & 31)); }
  float f() { return (u() >> 8) * (1.f / 16777216.f); } };
static const float PI = 3.14159265f;

enum Kind { SOLID, GLASS, HAIR };
struct Mat { Kind k = SOLID; V base{.5f}; float metal = 0, ax = .3f, ay = .3f, spec = .04f; V emit{0}; float ior = 1.5f; V coat{.04f}; float bare = 1; V sigma{0}; float sheen = 0; float through = .4f; function<void(V, V &, Mat &)> tex; };
struct Seg { V a, b; float ra, rb; };
struct Prim { float f[9]; int id; };                       // id >= 0 triangolo, < 0 filo
struct Node { float b[6][8]; int child[8]; int n[8]; };
struct Hit { float t; int id; float u, v; };

struct Scene {
  vector<Mat> mats; vector<V> P, N; vector<array<int, 3>> T; vector<short> tm; vector<Seg> S; vector<short> sm;
  vector<Prim> pr; vector<Node> nd;
  int add(const Mat &m) { mats.push_back(m); return mats.size() - 1; }
  // ---- costruzione dell'albero
  struct B2 { V lo, hi; int l, r, first, n; };
  vector<B2> b2; vector<V> lo, hi; vector<int> ix;
  static float area(V a, V b) { V d = b - a; return d.x * d.y + d.y * d.z + d.z * d.x; }
  static V vmin(V a, V b) { return {min(a.x, b.x), min(a.y, b.y), min(a.z, b.z)}; }
  static V vmax(V a, V b) { return {max(a.x, b.x), max(a.y, b.y), max(a.z, b.z)}; }
  int split(int f, int n) {
    B2 q; q.lo = V(1e30f); q.hi = V(-1e30f); V cl(1e30f), ch(-1e30f);
    for (int i = f; i < f + n; i++) { int p = ix[i]; q.lo = vmin(q.lo, lo[p]); q.hi = vmax(q.hi, hi[p]); V c = lo[p] + hi[p]; cl = vmin(cl, c); ch = vmax(ch, c); }
    q.first = f; q.n = n; q.l = q.r = -1; int me = b2.size(); b2.push_back(q); if (n <= 3) return me;
    const int K = 16; float best = 1e30f; int ba = -1, bk = 0;
    for (int a = 0; a < 3; a++) { float c0 = (&cl.x)[a], c1 = (&ch.x)[a]; if (c1 - c0 < 1e-9f) continue; float s = K / (c1 - c0);
      V bl[K], bh[K]; int bn[K] = {}; for (int k = 0; k < K; k++) bl[k] = V(1e30f), bh[k] = V(-1e30f);
      for (int i = f; i < f + n; i++) { int p = ix[i]; int k = min(K - 1, int(((&lo[p].x)[a] + (&hi[p].x)[a] - c0) * s)); bn[k]++; bl[k] = vmin(bl[k], lo[p]); bh[k] = vmax(bh[k], hi[p]); }
      float ra[K]; int rn[K]; V l(1e30f), h(-1e30f); int m = 0; for (int k = K - 1; k > 0; k--) { l = vmin(l, bl[k]); h = vmax(h, bh[k]); m += bn[k]; ra[k] = m ? area(l, h) : 0; rn[k] = m; }
      l = V(1e30f); h = V(-1e30f); m = 0; for (int k = 0; k < K - 1; k++) { l = vmin(l, bl[k]); h = vmax(h, bh[k]); m += bn[k]; if (!m || !rn[k + 1]) continue; float c = area(l, h) * m + ra[k + 1] * rn[k + 1]; if (c < best) best = c, ba = a, bk = k; } }
    int mid;
    if (ba < 0) mid = f + n / 2;
    else { if (n <= 4 && best >= area(q.lo, q.hi) * n) return me; float c0 = (&cl.x)[ba], s = K / ((&ch.x)[ba] - c0);
      mid = partition(ix.begin() + f, ix.begin() + f + n, [&](int p) { return min(K - 1, int(((&lo[p].x)[ba] + (&hi[p].x)[ba] - c0) * s)) <= bk; }) - ix.begin(); if (mid == f || mid == f + n) mid = f + n / 2; }
    int l = split(f, mid - f), r = split(mid, f + n - mid); b2[me].l = l; b2[me].r = r; return me; }
  int widen(int k) { int me = nd.size(); nd.emplace_back(); vector<int> c{b2[k].l, b2[k].r};
    if (b2[k].l < 0) c = {k};
    while (c.size() < 8) { int bi = -1; float ba = -1; for (int i = 0; i < (int)c.size(); i++) if (b2[c[i]].l >= 0) { float a = area(b2[c[i]].lo, b2[c[i]].hi); if (a > ba) ba = a, bi = i; } if (bi < 0) break; int q = c[bi]; c[bi] = b2[q].l; c.push_back(b2[q].r); }
    Node x; for (int i = 0; i < 8; i++) { if (i >= (int)c.size()) { for (int a = 0; a < 3; a++) x.b[a * 2][i] = 1e30f, x.b[a * 2 + 1][i] = -1e30f; x.child[i] = 0; x.n[i] = -1; continue; }
      B2 &q = b2[c[i]]; for (int a = 0; a < 3; a++) x.b[a * 2][i] = (&q.lo.x)[a] - 1e-4f, x.b[a * 2 + 1][i] = (&q.hi.x)[a] + 1e-4f; if (q.l < 0) x.child[i] = q.first, x.n[i] = q.n; else { x.n[i] = 0; x.child[i] = widen(c[i]); } }
    nd[me] = x; return me; }
  void build() {
    int nt = T.size(), ns = S.size(), n = nt + ns; lo.resize(n); hi.resize(n); ix.resize(n); iota(ix.begin(), ix.end(), 0);
    for (int i = 0; i < nt; i++) { V a = P[T[i][0]], b = P[T[i][1]], c = P[T[i][2]]; lo[i] = vmin(a, vmin(b, c)); hi[i] = vmax(a, vmax(b, c)); }
    for (int i = 0; i < ns; i++) { Seg &s = S[i]; lo[nt + i] = vmin(s.a - V(s.ra), s.b - V(s.rb)); hi[nt + i] = vmax(s.a + V(s.ra), s.b + V(s.rb)); }
    b2.reserve(n); split(0, n); nd.reserve(n / 3 + 8); widen(0); pr.resize(n);
    for (int i = 0; i < n; i++) { int p = ix[i]; Prim &q = pr[i]; if (p < nt) { V a = P[T[p][0]], e = P[T[p][1]] - a, g = P[T[p][2]] - a; float f[9] = {a.x, a.y, a.z, e.x, e.y, e.z, g.x, g.y, g.z}; memcpy(q.f, f, 36); q.id = p; }
      else { Seg &s = S[p - nt]; float f[9] = {s.a.x, s.a.y, s.a.z, s.b.x, s.b.y, s.b.z, s.ra, s.rb, 0}; memcpy(q.f, f, 36); q.id = -1 - (p - nt); } }
    vector<B2>().swap(b2); vector<V>().swap(lo); vector<V>().swap(hi); vector<int>().swap(ix); }
  static inline bool tri(const Prim &q, V o, V d, float tmax, float &t, float &u, float &v) { V e(q.f[3], q.f[4], q.f[5]), g(q.f[6], q.f[7], q.f[8]); V p = cross(d, g); float det = dot(e, p); if (fabsf(det) < 1e-14f) return false; float k = 1 / det; V s = o - V(q.f[0], q.f[1], q.f[2]); u = dot(s, p) * k; if (u < 0 || u > 1) return false; V c = cross(s, e); v = dot(d, c) * k; if (v < 0 || u + v > 1) return false; t = dot(g, c) * k; return t > 1e-4f && t < tmax; }
  static inline bool seg(const Prim &q, V o, V d, float tmax, float &t, float &u, float &side) { V a(q.f[0], q.f[1], q.f[2]), b(q.f[3], q.f[4], q.f[5]); V v = b - a, w = o - a; float B = dot(d, v), C = dot(v, v), D = dot(d, w), E = dot(v, w), den = C - B * B; if (den < 1e-12f) return false; u = clampf((E - B * D) / den, 0, 1); V p = a + v * u; float s = dot(p - o, d); if (s < 1e-4f) return false; V m = o + d * s - p; float r = q.f[6] + (q.f[7] - q.f[6]) * u, dd = dot(m, m); if (dd >= r * r) return false; float h = sqrtf(dd) / r; t = s - r * sqrtf(1 - h * h); side = h; return t > 1e-4f && t < tmax; }
  template <class F> inline void walk(V o, V d, float &tmax, F leaf) const {
    float ix_ = 1 / (fabsf(d.x) < 1e-12f ? 1e-12f : d.x), iy = 1 / (fabsf(d.y) < 1e-12f ? 1e-12f : d.y), iz = 1 / (fabsf(d.z) < 1e-12f ? 1e-12f : d.z); int sx = ix_ < 0, sy = iy < 0, sz = iz < 0;
    __m256 ox = _mm256_set1_ps(o.x), oy = _mm256_set1_ps(o.y), oz = _mm256_set1_ps(o.z), dx = _mm256_set1_ps(ix_), dy = _mm256_set1_ps(iy), dz = _mm256_set1_ps(iz);
    struct E { int c, n; float t; } st[256]; int sp = 0; st[sp++] = {0, 0, 0};
    while (sp) { E e = st[--sp]; if (e.t > tmax) continue; if (e.n > 0) { if (leaf(e.c, e.n)) return; continue; }
      const Node &q = nd[e.c]; auto ax = [&](const float *b, __m256 o_, __m256 i) { return _mm256_mul_ps(_mm256_sub_ps(_mm256_loadu_ps(b), o_), i); };
      __m256 tn = _mm256_max_ps(_mm256_max_ps(ax(q.b[sx], ox, dx), ax(q.b[2 + sy], oy, dy)), _mm256_max_ps(ax(q.b[4 + sz], oz, dz), _mm256_setzero_ps()));
      __m256 tf = _mm256_min_ps(_mm256_min_ps(ax(q.b[1 - sx], ox, dx), ax(q.b[3 - sy], oy, dy)), _mm256_min_ps(ax(q.b[5 - sz], oz, dz), _mm256_set1_ps(tmax)));
      int m = _mm256_movemask_ps(_mm256_cmp_ps(tn, tf, _CMP_LE_OQ)); if (!m) continue; alignas(32) float tt[8]; _mm256_store_ps(tt, tn); int base = sp;
      while (m) { int i = __builtin_ctz(m); m &= m - 1; if (q.n[i] < 0) continue; E x{q.child[i], q.n[i], tt[i]}; int k = sp++; while (k > base && st[k - 1].t < x.t) st[k] = st[k - 1], k--; st[k] = x; } } }
  bool closest(V o, V d, Hit &h) const { h.t = 1e30f; h.id = INT_MAX; float tm = 1e30f;
    walk(o, d, tm, [&](int f, int n) { for (int i = f; i < f + n; i++) { const Prim &q = pr[i]; float t, u, v = 0; if (q.id >= 0 ? tri(q, o, d, tm, t, u, v) : seg(q, o, d, tm, t, u, v)) { tm = t; h = {t, q.id, u, v}; } } return false; }); return h.id != INT_MAX; }
  // quanta luce passa: il vetro la lascia passare, il resto la ferma
  float clear(V o, V d, float tmax) const { float k = 1; walk(o, d, tmax, [&](int f, int n) { for (int i = f; i < f + n; i++) { const Prim &q = pr[i]; float t, u, v; if (q.id >= 0) { if (tri(q, o, d, tmax, t, u, v)) { if (mats[tm[q.id]].k == GLASS) k *= .93f; else { k = 0; return true; } } } else if (seg(q, o, d, tmax, t, u, v)) { k = 0; return true; } } return k < .01f; }); return k; }
};

// ---- luci da studio: pannelli luminosi a distanza finita, così sulle facce piane si vede una sfumatura
struct Card { V c, u, v, n; V col; float soft, area; };
struct Lights { vector<Card> k; vector<float> cdf; function<V(V)> amb = [](V) { return V(0); };
  void add(V c, V look, float hw, float hh, V col, float soft = .35f, float roll = 0) { Card q; q.c = c; q.n = norm(look - c); V up = fabsf(q.n.y) > .95f ? V(1, 0, 0) : V(0, 1, 0); V u = norm(cross(up, q.n)), v = cross(q.n, u); V u2 = u * cosf(roll) + v * sinf(roll), v2 = v * cosf(roll) - u * sinf(roll); q.u = u2 * hw; q.v = v2 * hh; q.col = col; q.soft = soft; q.area = 4 * hw * hh; k.push_back(q); }
  void done() { float s = 0; for (auto &q : k) s += q.area * lum(q.col), cdf.push_back(s); for (auto &c : cdf) c /= s; }
  float prob(int i) const { return cdf[i] - (i ? cdf[i - 1] : 0); }
  static V glow(const Card &q, float a, float b) { float w = len(q.u), h = len(q.v), r = q.soft * min(w, h); float dx = max(fabsf(a) * w - (w - r), 0.f), dy = max(fabsf(b) * h - (h - r), 0.f); float e = 1 - smooth(.0f, 1.f, sqrtf(dx * dx + dy * dy) / r); return q.col * (e * (.78f + .22f * b)); }
  int hit(V o, V d, float &t, V &e) const { int bi = -1; t = 1e30f; for (int i = 0; i < (int)k.size(); i++) { const Card &q = k[i]; float dn = dot(d, q.n); if (dn >= -1e-5f) continue; float s = dot(q.c - o, q.n) / dn; if (s <= 0 || s >= t) continue; V p = o + d * s - q.c; float a = dot(p, q.u) / dot(q.u, q.u), b = dot(p, q.v) / dot(q.v, q.v); if (fabsf(a) > 1 || fabsf(b) > 1) continue; t = s; bi = i; e = glow(q, a, b); } return bi; } };

static inline void frame(V n, V &t, V &b) { float s = copysignf(1, n.z), a = -1 / (s + n.z), c = n.x * n.y * a; t = V(1 + s * n.x * n.x * a, s * c, -s * n.x); b = V(c, s + n.y * n.y * a, -n.y); }
static inline V cosdir(V n, Rng &g) { float a = 2 * PI * g.f(), r = g.f(), s = sqrtf(r); V t, b; frame(n, t, b); return norm(t * (s * cosf(a)) + b * (s * sinf(a)) + n * sqrtf(max(0.f, 1 - r))); }
struct Bsdf { V n, t, b; Mat m; V f0, diff; float pd;
  void set(V n_, V tan, const Mat &m_) { n = n_; m = m_; V q = tan - n * dot(tan, n); if (dot(q, q) < 1e-6f) frame(n, t, b); else t = norm(q), b = cross(n, t); f0 = lerp(V(m.spec), m.base, m.metal); diff = m.base * (1 - m.metal); float a = lum(diff), s = lum(f0) + .06f; pd = a / (a + s); if (a < 1e-4f) pd = 0; }
  float D(V h) const { float x = dot(h, t) / m.ax, y = dot(h, b) / m.ay, z = dot(h, n), k = x * x + y * y + z * z; return 1 / (PI * m.ax * m.ay * k * k); }
  float lam(V w) const { float x = dot(w, t) * m.ax, y = dot(w, b) * m.ay, z = dot(w, n); return (-1 + sqrtf(1 + (x * x + y * y) / max(z * z, 1e-9f))) * .5f; }
  V eval(V o, V i, float &pdf) const { float ci = dot(n, i), co = dot(n, o); pdf = 0; if (ci <= 1e-5f || co <= 1e-5f) return V(0); V h = norm(o + i); float d = D(h), lo = lam(o), li = lam(i), c = clampf(1 - dot(o, h), 0, 1), c5 = c * c * c * c * c; V F = f0 + (V(1) - f0) * (c5 * clampf(1 - max(m.ax, m.ay) * .6f, 0, 1)); float g = 1 / (1 + lo + li); V r = F * (d * g / (4 * co)) + diff * (ci / PI) * (V(1) - F); if (m.sheen > 0) { float q = 1 - co; r += m.base * (m.sheen * q * q * q * ci / PI); } pdf = pd * ci / PI + (1 - pd) * d / ((1 + lo) * 4 * co); return r; }
  V sample(V o, Rng &g) const { if (g.f() < pd) return cosdir(n, g); V v(dot(o, t) * m.ax, dot(o, b) * m.ay, dot(o, n)); v = norm(v); float l = v.x * v.x + v.y * v.y; V T1 = l > 0 ? V(-v.y, v.x, 0) / sqrtf(l) : V(1, 0, 0), T2 = cross(v, T1); float r = sqrtf(g.f()), ph = 2 * PI * g.f(), a = r * cosf(ph), c = r * sinf(ph), s = .5f * (1 + v.z); c = (1 - s) * sqrtf(1 - a * a) + s * c; V q = T1 * a + T2 * c + v * sqrtf(max(0.f, 1 - a * a - c * c)); V h = norm(t * (m.ax * q.x) + b * (m.ay * q.y) + n * max(0.f, q.z)); return h * (2 * dot(o, h)) - o; } };

struct Aov { float a = 0; V n{0}; V al{0}; float z = 0; };
struct Tracer { const Scene &S; const Lights &L; function<V(V)> tangent; int maxd = 48; float clampv = 12;
  V light(V p, Rng &g, V &dir, float &pdf, float &dist, float r = -1) const { if (r < 0) r = g.f(); int i = lower_bound(L.cdf.begin(), L.cdf.end(), r) - L.cdf.begin(); i = min(i, (int)L.k.size() - 1); const Card &q = L.k[i]; float a = 2 * g.f() - 1, b = 2 * g.f() - 1; V d = q.c + q.u * a + q.v * b - p; float d2 = dot(d, d); dist = sqrtf(d2); dir = d / dist; float cs = -dot(dir, q.n); if (cs <= 0) { pdf = 0; return V(0); } pdf = L.prob(i) * d2 / (cs * q.area); return Lights::glow(q, a, b); }
  float lightpdf(int i, V d, float t) const { const Card &q = L.k[i]; float cs = -dot(d, q.n); return L.prob(i) * t * t / (max(cs, 1e-6f) * q.area); }
  struct Way { V o, d, b; int k; };
  V trace(V o, V d, Rng &g, Aov &av) const {
    Way st[24]; int sp = 0, ways = 0; st[sp++] = {o, d, V(1), 0}; V sum(0); bool first = true;
    while (sp) { Way w = st[--sp]; sum += follow(w, g, av, first, st, sp, ways); }
    return sum; }
  V follow(Way way, Rng &g, Aov &av, bool &first, Way *st, int &sp, int &ways) const {
    V o = way.o, d = way.d;
    V R(0), b = way.b; bool spec = true; float pb = 0; int cross_ = 0; bool nee = false, bounced = false; int rough = 0;
    for (int k = way.k; k < maxd; k++) { Hit h; if (!S.closest(o, d, h)) { float t; V e; int i = L.hit(o, d, t, e); float w = 1; if (first) break; if (i < 0) e = L.amb(d); else if (nee) { if (cross_ || bounced) w = 0; else { float pl = lightpdf(i, d, t); w = pb * pb / (pb * pb + pl * pl); } } V c = b * e * w; if (rough) { float m = mx(c); if (m > clampv) c = c * (clampv / m); } R += c; break; }
      V p = o + d * h.t;
      if (h.id >= 0) { auto &T = S.T[h.id]; const Mat &m0 = S.mats[S.tm[h.id]]; V n = norm(S.N[T[0]] * (1 - h.u - h.v) + S.N[T[1]] * h.u + S.N[T[2]] * h.v); V gn = norm(cross(S.P[T[1]] - S.P[T[0]], S.P[T[2]] - S.P[T[0]])); if (dot(gn, n) < 0) gn = -gn;
        if (first) { av.a = 1; av.n = n; av.z = p.z; av.al = m0.k == GLASS ? V(1) : m0.base; first = false; }
        if (m0.k == GLASS) { bool in = dot(d, gn) > 0; if (in) { b *= V(expf(-m0.sigma.x * h.t), expf(-m0.sigma.y * h.t), expf(-m0.sigma.z * h.t)); n = -n; gn = -gn; } if (dot(d, n) > -1e-3f) n = gn;
          float c = clampf(-dot(d, n), 0, 1), e = in ? m0.ior : 1 / m0.ior, s2 = e * e * (1 - c * c); V refl = d + n * (2 * c); if (dot(refl, gn) < 0) refl = norm(refl - gn * (1.02f * dot(refl, gn)));
          if (s2 >= 1) { d = refl; o = p + gn * 1e-3f; bounced = true; continue; }
          float ct = sqrtf(1 - s2), rs = (e * c - ct) / (e * c + ct), rp = (c - e * ct) / (c + e * ct); rs = (1 / e * ct - c) / (1 / e * ct + c); float F = .5f * (rs * rs + rp * rp); float gz = powf(1 - (in ? ct : c), 5); V Rf = m0.coat * (1 - gz) + V(1) * gz; Rf = Rf * (1 - m0.bare) + V(F) * m0.bare;
          if (rough == 0 && k < 14 && ways < 7 && sp < 22 && mx(b * Rf) > .005f && mx(b * (V(1) - Rf)) > .02f) { ways++; st[sp++] = {p + gn * 1e-3f, refl, b * Rf, k + 1}; b *= V(1) - Rf; d = norm(d * e + n * (e * c - ct)); o = p - gn * 1e-3f; cross_++; continue; }
          float pr = clampf(mx(Rf) * (k < 14 ? 4.f : 1.5f), .06f, .6f); if (mx(Rf) > .5f) pr = mx(Rf); if (k > 26) pr = min(pr, .1f);
          if (g.f() < pr) { b *= Rf / pr; d = refl; o = p + gn * 1e-3f; bounced = true; } else { b *= (V(1) - Rf) / (1 - pr); d = norm(d * e + n * (e * c - ct)); o = p - gn * 1e-3f; cross_++; }
          if (k > 10) { float q = min(1.f, mx(b) * 1.5f); if (g.f() >= q) break; b = b / q; } continue; }
        if (dot(gn, d) > 0) { gn = -gn; n = -n; } if (dot(n, d) > -1e-3f) n = norm(n - d * (dot(n, d) + 2e-3f));
        Bsdf f; Mat m = m0; if (m.tex) m.tex(p, n, m); f.set(n, tangent(p), m); R += b * m.emit; V wo = -d; V q = p + gn * 1.5e-3f;
        { int nl = rough == 0 ? 3 : 1; float r0 = g.f(); for (int q_ = 0; q_ < nl; q_++) { V l; float pl, ds; V e = light(q, g, l, pl, ds, min((q_ + r0) / nl, .99999f)); if (pl > 0 && dot(gn, l) > 0) { float pf; V v = f.eval(wo, l, pf); if (mx(v) > 0) { float t = S.clear(q, l, ds * .999f); if (t > 0) { float w = pl * pl / (pl * pl + pf * pf); V c = b * v * e * (t * w / pl / nl); if (rough) { float mm = mx(c); if (mm > clampv) c = c * (clampv / mm); } R += c; } } } } }
        V i = f.sample(wo, g); if (dot(i, gn) <= 0) break; V v = f.eval(wo, i, pb); if (pb <= 1e-9f) break; b *= v / pb; d = norm(i); o = q; spec = false; nee = true; cross_ = 0; bounced = false; rough++;
        if (rough > 9) break; if (rough > 2) { float r = min(.95f, mx(b)); if (g.f() >= r) break; b = b / r; } }
      else { const Seg &s = S.S[-1 - h.id]; const Mat &m = S.mats[S.sm[-1 - h.id]]; V tg = norm(s.b - s.a), fc = norm(-(d - tg * dot(d, tg))), c = lerp(s.a, s.b, h.u), sd = p - c; sd = sd - tg * dot(sd, tg); sd = sd - fc * dot(sd, fc); float ls = len(sd); sd = ls > 1e-9f ? sd / ls : cross(tg, fc); float hh = clampf(h.v, 0, .999f); V n = norm(sd * hh + fc * sqrtf(1 - hh * hh)); if (first) { av.a = 1; av.n = n; av.z = p.z; av.al = m.base; first = false; }
        Mat mm = m; if (mm.tex) mm.tex(p, n, mm); float r = lerp(V(s.ra), V(s.rb), h.u).x; V wo = -d; auto ev = [&](V l) { float nl = dot(n, l); V v = mm.base * (nl > 0 ? nl * (1 - mm.through) : -nl * mm.through) * (1 / PI); float a = dot(tg, l), e = dot(tg, wo), sp = sqrtf(max(0.f, 1 - a * a)) * sqrtf(max(0.f, 1 - e * e)) - a * e; if (nl > -.2f) v += V(mm.spec) * powf(max(sp, 0.f), 26) * 1.2f; return v; };
        { V l; float pl, ds; V e = light(p, g, l, pl, ds); if (pl > 0) { V v = ev(l); if (mx(v) > 0) { V q = p + n * (r * .3f) + l * (r * 1.6f); float t = S.clear(q, l, ds * .999f); if (t > 0) { V cc = b * v * e * (t / pl); float mm2 = mx(cc); if (mm2 > clampv) cc = cc * (clampv / mm2); R += cc; } } } }
        bool th = g.f() < mm.through; V i = cosdir(th ? -n : n, g); b *= mm.base; d = i; o = p + i * (r * 1.6f) + (th ? n * (-r * 2) : n * (r * .3f)); pb = 0; spec = false; nee = true; cross_ = 0; bounced = false; rough++; if (rough > 14) break; if (rough > 4) { float q = min(.97f, mx(b)); if (g.f() >= q) break; b = b / q; } }
    }
    if (!(R.x >= 0 && R.y >= 0 && R.z >= 0 && isfinite(R.x + R.y + R.z))) return V(0); return R; } };

// ---- profili torniti, con gli spigoli arrotondati
struct Pr { double r, z, nr, nz; };
struct Pt { double r, z, f; };
static vector<vector<Pr>> turned(const vector<Pt> &c, double step = .6) { vector<vector<Pr>> out; vector<Pr> cur; int n = c.size(); vector<array<double, 2>> in(n), ou(n);
  for (int i = 0; i < n; i++) { in[i] = ou[i] = {c[i].r, c[i].z}; if (i == 0 || i == n - 1 || c[i].f <= 0) continue; double ax = c[i - 1].r - c[i].r, az = c[i - 1].z - c[i].z, bx = c[i + 1].r - c[i].r, bz = c[i + 1].z - c[i].z, la = hypot(ax, az), lb = hypot(bx, bz); ax /= la; az /= la; bx /= lb; bz /= lb; double cs = clamp(ax * bx + az * bz, -1., 1.), half = acos(cs) / 2, tl = min(c[i].f / tan(half), .49 * min(la, lb)); in[i] = {c[i].r + ax * tl, c[i].z + az * tl}; ou[i] = {c[i].r + bx * tl, c[i].z + bz * tl}; }
  for (int i = 0; i + 1 < n; i++) { double x0 = ou[i][0], z0 = ou[i][1], x1 = in[i + 1][0], z1 = in[i + 1][1], l = hypot(x1 - x0, z1 - z0); double tr = (c[i + 1].r - c[i].r), tz = (c[i + 1].z - c[i].z), tl = hypot(tr, tz); tr /= tl; tz /= tl; int m = max(1, (int)ceil(l / step)); for (int k = 0; k <= m; k++) { double t = double(k) / m; if (k == 0 && !cur.empty() && l > 1e-9 && c[i].f > 0) continue; cur.push_back({x0 + (x1 - x0) * t, z0 + (z1 - z0) * t, tz, -tr}); }
    if (i + 2 < n && c[i + 1].f > 0) { double r2 = c[i + 2].r - c[i + 1].r, z2 = c[i + 2].z - c[i + 1].z, l2 = hypot(r2, z2); r2 /= l2; z2 /= l2; double a0 = atan2(tz, tr), a1 = atan2(z2, r2), da = remainder(a1 - a0, 2 * M_PI); int q = max(3, (int)(fabs(da) / .09)); double px = in[i + 1][0], pz = in[i + 1][1], qx = ou[i + 1][0], qz = ou[i + 1][1], ch = hypot(qx - px, qz - pz), rad = ch / (2 * sin(fabs(da) / 2) + 1e-12), sg = da > 0 ? 1 : -1, cx = px - sg * tz * rad, cz = pz + sg * tr * rad; for (int k = 1; k <= q; k++) { double a = a0 + da * k / q, tx = cos(a), ty = sin(a); cur.push_back({cx + sg * ty * rad, cz - sg * tx * rad, ty, -tx}); } }
    else if (i + 2 < n) { out.push_back(cur); cur.clear(); } }
  out.push_back(cur); return out; }
typedef function<array<double, 2>(double)> Lobe;       // quanto sporge e la sua pendenza, per angolo
static void spin(Scene &S, const vector<vector<Pr>> &pr, int mat, int nth = 1440, Lobe lobe = nullptr, double w0 = 0, double w1 = 1) {
  for (auto &p : pr) { int m = p.size(), base = S.P.size(); for (int i = 0; i < m; i++) for (int j = 0; j < nth; j++) { double a = 2 * M_PI * j / nth, c = cos(a), s = sin(a), r = p[i].r, w = 0, dw = 0, dl = 0, ds = 0; if (lobe) { double t = clamp((r - w0) / (w1 - w0), 0., 1.); w = t * t * (3 - 2 * t); dw = 6 * t * (1 - t) / (w1 - w0); auto q = lobe(a); dl = q[0]; ds = q[1]; }
        double rr = r + dl * w, tr = -p[i].nz, tz = p[i].nr, A = tr * (1 + dl * dw), er = rr * tz, et = -ds * w * tz, ez = -rr * A; if (er * p[i].nr + ez * p[i].nz < 0) er = -er, et = -et, ez = -ez; if (rr < 1e-6) er = 0, et = 0, ez = p[i].nz; V n = norm(V(er * c - et * s, er * s + et * c, ez)); S.P.push_back(V(rr * c, rr * s, p[i].z)); S.N.push_back(n); }
    for (int i = 0; i + 1 < m; i++) for (int j = 0; j < nth; j++) { int k = (j + 1) % nth, a = base + i * nth + j, b = base + i * nth + k, c = a + nth, d = b + nth; auto put = [&](int x, int y, int z) { V q = cross(S.P[y] - S.P[x], S.P[z] - S.P[x]); if (dot(q, q) < 1e-16f) return; S.T.push_back({x, y, z}); S.tm.push_back(mat); }; put(a, b, d); put(a, d, c); } } }
// una lente: due calotte e il bordo. R > 0 bombata verso chi guarda
static void lens(Scene &S, double a, double zf, double Rf, double zb, double Rb, int mat, int nr = 220, int nth = 1080) { auto cap = [&](double z0, double R, double r) { return z0 + (R > 0 ? sqrt(R * R - r * r) - R : -(sqrt(R * R - r * r) + R)); }; auto nrm = [&](double R, double r) { double s = r / fabs(R), c = sqrt(1 - s * s); return array<double, 2>{R > 0 ? s : -s, c}; };
  vector<Pr> b, f, e; for (int i = 0; i <= nr; i++) { double r = a * i / nr; auto n = nrm(Rb, r); b.push_back({r, cap(zb, Rb, r), -n[0], -n[1]}); } for (int i = nr; i >= 0; i--) { double r = a * i / nr; auto n = nrm(Rf, r); f.push_back({r, cap(zf, Rf, r), n[0], n[1]}); } e.push_back({a, cap(zb, Rb, a), 1, 0}); e.push_back({a, cap(zf, Rf, a), 1, 0}); spin(S, {b, e, f}, mat, nth); }

struct View { float cx = 0, cy = 0, w = 72, dist = 170; int px = 512, spp = 32; uint64_t seed = 1; float yaw = 0, pitch = 0; }; // yaw, pitch: gradi, l'obiettivo visto di tre quarti
static void render(const Scene &S, const Lights &L, function<V(V)> tan, const View &v, const string &out, float clampv = 12) {
  const float ya = v.yaw * float(M_PI) / 180, pa = v.pitch * float(M_PI) / 180; auto turn = [&](V q) { V a(q.x, q.y * cosf(pa) - q.z * sinf(pa), q.y * sinf(pa) + q.z * cosf(pa)); return V(a.x * cosf(ya) + a.z * sinf(ya), a.y, -a.x * sinf(ya) + a.z * cosf(ya)); };
  int W = v.px; vector<float> F((size_t)W * W * 8); Tracer T{S, L, tan}; T.clampv = clampv; atomic<int> done{0}; double t0 = omp_get_wtime(); const int B = 32; int nb = (W + B - 1) / B;
#pragma omp parallel for schedule(dynamic, 1)
  for (int q = 0; q < nb * nb; q++) { int bx = q % nb * B, by = q / nb * B; for (int y = by; y < min(W, by + B); y++) for (int x = bx; x < min(W, bx + B); x++) { Rng g(v.seed * 1000003ull + (uint64_t)y * W + x); V c(0), n(0); float a = 0, z = 0; int m = max(1, (int)sqrtf(v.spp)); int tot = 0;
        for (int s = 0; s < v.spp; s++) { float jx = (s % m + g.f()) / m, jy = ((s / m) % m + g.f()) / m; if (s >= m * m) jx = g.f(), jy = g.f(); V p(v.cx + ((x + jx) / W - .5f) * v.w, v.cy - ((y + jy) / W - .5f) * v.w, 0), o(v.cx * .0f, v.cy * .0f, v.dist); if (v.yaw || v.pitch) p = turn(p), o = turn(o); V d = norm(p - o); Aov av; V r = T.trace(o, d, g, av); if (av.a > 0) c += r; a += av.a; n += av.n; z += av.z; tot++; if (s == 7 && a == 0) break; }
        float *f = &F[((size_t)y * W + x) * 8]; float k = 1.f / tot; f[0] = c.x * k; f[1] = c.y * k; f[2] = c.z * k; f[3] = a * k; f[4] = n.x * k; f[5] = n.y * k; f[6] = n.z * k; f[7] = z * k; }
    int k = ++done; if (k % max(1, nb * nb / 20) == 0) fprintf(stderr, "%d%% %.0fs\n", k * 100 / (nb * nb), omp_get_wtime() - t0); }
  FILE *f = fopen(out.c_str(), "wb"); fwrite(F.data(), 4, F.size(), f); fclose(f); fprintf(stderr, "fatto in %.0fs\n", omp_get_wtime() - t0); }
