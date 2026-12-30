// Il logo di GcamPro in 3D: il nostro obiettivo, con la ghiera a petali di Material 3 e un anello di vetro.
#include "motore.hpp"
static vector<uint8_t> text; static const int TW = 16384, TH = 224;
static float letters(float x, float y, float r0, float r1) { float r = hypotf(x, y); if (r < r0 || r > r1 || text.empty()) return 0; float u = atan2f(x, y) / (2 * PI) + .5f, v = (r1 - r) / (r1 - r0); float a = u * TW - .5f, b = v * TH - .5f; int i = floorf(a), j = floorf(b); a -= i; b -= j; auto at = [&](int p, int q) { p = (p + TW) % TW; q = min(max(q, 0), TH - 1); return text[(size_t)q * TW + p] / 255.f; }; return (at(i, j) * (1 - a) + at(i + 1, j) * a) * (1 - b) + (at(i, j + 1) * (1 - a) + at(i + 1, j + 1) * a) * b; }
struct Opt { map<string, string> m; float f(const string &k, float d) { return m.count(k) ? stof(m[k]) : d; } string s(const string &k, string d) { return m.count(k) ? m[k] : d; } };
// colori lungo il giro, dall'ora dorata (in basso a destra) all'ora blu (in alto a sinistra)
static V dusk(float x, float y, int kind) { float t = .5f + .5f * (x * .62f - y * .78f) / max(hypotf(x, y), 1e-6f); static const uint32_t A[3][5] = {{0x5a6cff, 0x9a5bff, 0xff5a8c, 0xff8a3c, 0xffc65a}, {0x1fae7a, 0xc8323c, 0xe0262e, 0xd2302c, 0xffc65a}, {0xc9d4ff, 0xaab6ff, 0x9fa8ff, 0xc3a8ff, 0xffb9a0}}; float p = clampf(t, 0, .9999f) * 4; int i = p; return lerp(hex(A[kind][i]), hex(A[kind][i + 1]), smooth(0, 1, p - i)); }

// ------------------------------------------------------------------ il cappello: panno rosso e pelo bianco, filo per filo
struct Hat { V p[8]; float a[8], b[8]; int n; float hs; V at(float t) const { return spl(p, t); } V spl(const V *q, float t) const { float x = clampf(t, 0, 1) * (n - 1); int i = min((int)x, n - 2); x -= i; auto g = [&](int k) { return k < 0 ? q[0] * 2 - q[1] : k >= n ? q[n - 1] * 2 - q[n - 2] : q[k]; }; V A = g(i - 1), B = g(i), C = g(i + 1), D = g(i + 2); return (B * 2 + (C - A) * x + (A * 2 - B * 5 + C * 4 - D) * (x * x) + (B * 3 - A - C * 3 + D) * (x * x * x)) * .5f; }
  float num(const float *q, float t) const { V w[8]; for (int i = 0; i < n; i++) w[i] = V(q[i]); return spl(w, t).x; }
  static float wave(float x, float y) { return sinf(x * 1.7f + 1.3f * sinf(y * 1.1f)) * .5f + sinf(x * 3.1f - y * 2.3f + 1.7f) * .3f + sinf(y * 4.7f + x * .9f) * .2f; }
  V pos(float t, float f) const { V c = at(t), d = norm(at(min(t + .01f, 1.f)) - at(max(t - .01f, 0.f))); V s = norm(V(d.y, -d.x, 0)), z = norm(cross(s, d)); float ra = num(a, t), rb = num(b, t), bend = smooth(.18f, .5f, t) * (1 - smooth(.86f, 1, t)); float in = .5f - .5f * cosf(f); float k = 1 + bend * (.040f * sinf(t * 40 + 1.3f * sinf(f * 2)) * (.15f + .85f * in) + .035f * wave(t * 9, f * 2)) + .022f * wave(t * 6 + 4, f * 2); k -= .16f * smooth(.30f, .44f, t) * (1 - smooth(.50f, .62f, t)) * smooth(.3f, 1, in); return c + (s * (cosf(f) * ra) + z * (sinf(f) * rb)) * k; } };
static void hat(Scene &S, const Opt &o_) { Opt o = o_; Rng g(77); auto fabric = [](V b, float sheen) { Mat m; m.base = b; m.ax = m.ay = .7f; m.spec = .03f; m.sheen = sheen; return m; }; auto hair = [](V b, float th, float sp) { Mat m; m.k = HAIR; m.base = b; m.through = th; m.spec = sp; return m; };
  int cloth = S.add(fabric(V(.40f, .006f, .010f), 1.2f)), nap = S.add(hair(V(.66f, .012f, .018f), .30f, .05f)), core = S.add(fabric(V(.86f, .86f, .88f), 0)), fur = S.add(hair(V(.955f, .955f, .97f), .46f, .05f));
  float hs = o.f("hs", .86f); V C(o.f("hx", 14.2f), o.f("hy", 25.6f), o.f("hz", 3.0f)); float rot = o.f("hr", -.50f); V u(cosf(rot), sinf(rot), 0), n(-sinf(rot), cosf(rot), 0); auto W = [&](float x, float y, float z) { return C + (u * x + n * y + V(0, 0, 1) * z) * hs; };
  Hat h; h.n = 7; h.p[0] = W(0, -1.0f, 0); h.p[1] = W(1.0f, 7.5f, .6f); h.p[2] = W(4.6f, 14.6f, 1.8f); h.p[3] = W(12.2f, 18.6f, 3.6f); h.p[4] = W(20.4f, 16.6f, 5.6f); h.p[5] = W(25.4f, 9.6f, 7.2f); h.p[6] = W(27.4f, 1.8f, 8.0f);
  float A[7] = {16.6f, 14.6f, 11.6f, 8.4f, 5.8f, 4.0f, 2.3f}, B[7] = {9.6f, 9.0f, 8.0f, 6.6f, 5.0f, 3.7f, 2.3f}; for (int i = 0; i < 7; i++) h.a[i] = A[i] * hs, h.b[i] = B[i] * hs;
  int nu = 420, nv = 520, base = S.P.size(); auto nrm = [&](float t, float f) { V a = h.pos(min(t + .002f, 1.f), f) - h.pos(max(t - .002f, 0.f), f), b = h.pos(t, f + .004f) - h.pos(t, f - .004f); V q = norm(cross(b, a)); V out = h.pos(t, f) - h.at(t); return dot(q, out) < 0 ? -q : q; };
  for (int i = 0; i <= nu; i++) for (int j = 0; j < nv; j++) { float t = float(i) / nu, f = 2 * PI * j / nv; S.P.push_back(h.pos(t, f)); S.N.push_back(nrm(t, f)); }
  for (int i = 0; i < nu; i++) for (int j = 0; j < nv; j++) { int k = (j + 1) % nv, a = base + i * nv + j, b = base + i * nv + k, c = a + nv, d = b + nv; S.T.push_back({a, b, d}); S.tm.push_back(cloth); S.T.push_back({a, d, c}); S.tm.push_back(cloth); }
  auto strand = [&](V p, V d, float l, float r, int segs, float curl, float drop, int mat) { V a = p, v = d; float r0 = r; V side = norm(V(g.f() - .5f, g.f() - .5f, g.f() - .5f)); for (int s = 0; s < segs; s++) { float r1 = r * (1 - .72f * (s + 1) / segs); V b = a + v * (l / segs); S.S.push_back({a, b, r0, r1}); S.sm.push_back(mat); a = b; r0 = r1; v = norm(v + side * curl + V(0, -drop, 0)); } };
  float dens = o.f("pelo", 1);
  { long m = 260000 * dens; for (long i = 0; i < m; i++) { float t = .01f + .985f * powf(g.f(), 1.25f), f = 2 * PI * g.f(); V p = h.pos(t, f), q = nrm(t, f); if (q.z < -.45f) continue; V j(g.f() - .5f, g.f() - .5f, g.f() - .5f); strand(p - q * .02f, norm(q + j * 1.3f + V(.1f, -.25f, 0)), hs * (.34f + .26f * g.f()), .020f, 2, .25f, .1f, nap); } }
  // il bordo di pelo: una ciambella attorno all'apertura, appoggiata sulla ghiera
  float ea = 17.3f * hs, eb = 10.6f * hs, R0 = o.f("bordo", 2.7f) * hs; auto rim = [&](float a) { V c = h.p[0]; float sag = -.9f * hs * cosf(2 * a); return c + u * (cosf(a) * ea) + V(0, 0, 1) * (sinf(a) * eb) + n * (sag - .4f * hs); }; auto onrim = [&](float a, float f, float r, V &q) { V c = rim(a), d = norm(rim(a + .01f) - rim(a - .01f)); V x = norm(cross(d, n)), y = cross(x, d); if (dot(x, c - h.p[0]) < 0) x = -x; q = norm(x * cosf(f) + y * sinf(f)); float bump = 1 + .10f * sinf(a * 11 + 2 * sinf(f)) + .08f * sinf(a * 23 + f * 3); return c + q * (r * bump); };
  { int a0 = 260, f0 = 48, bs = S.P.size(); for (int i = 0; i < a0; i++) for (int j = 0; j < f0; j++) { V q; V p = onrim(2 * PI * i / a0, 2 * PI * j / f0, R0 * .92f, q); S.P.push_back(p); S.N.push_back(q); } for (int i = 0; i < a0; i++) for (int j = 0; j < f0; j++) { int i1 = (i + 1) % a0, j1 = (j + 1) % f0, a = bs + i * f0 + j, b = bs + i1 * f0 + j, c = bs + i1 * f0 + j1, d = bs + i * f0 + j1; S.T.push_back({a, b, c}); S.tm.push_back(core); S.T.push_back({a, c, d}); S.tm.push_back(core); } }
  auto tuft = [&](float x, float y, float s) { return V(Hat::wave(x * s, y * s), Hat::wave(y * s + 5, x * s * 1.3f + 2), Hat::wave(x * s * .8f + 9, y * s + 7)); };
  { long m = 330000 * dens; for (long i = 0; i < m; i++) { float a = 2 * PI * g.f(), f = 2 * PI * g.f(); V q; V p = onrim(a, f, R0 * .90f, q); if (q.z < -.55f && p.z < 0) continue; V k = tuft(a * 17, f * 5, 1.0f), j(g.f() - .5f, g.f() - .5f, g.f() - .5f); strand(p, norm(q + k * .55f + j * .55f + V(0, -.10f, 0)), hs * (1.55f + 1.25f * g.f()) * (1 + .22f * k.x), .026f + .012f * g.f(), 4, .20f, .07f, fur); } }
  { V c = h.p[6] + V(.5f, -3.0f, .4f) * hs; float r = 3.15f * hs; int n1 = 60, n2 = 90, bs = S.P.size(); for (int i = 0; i <= n1; i++) for (int j = 0; j < n2; j++) { float a = PI * i / n1, f = 2 * PI * j / n2; V q(sinf(a) * cosf(f), cosf(a), sinf(a) * sinf(f)); S.P.push_back(c + q * r); S.N.push_back(q); } for (int i = 0; i < n1; i++) for (int j = 0; j < n2; j++) { int j1 = (j + 1) % n2, a = bs + i * n2 + j, b = bs + i * n2 + j1, d = a + n2, e = b + n2; S.T.push_back({a, b, e}); S.tm.push_back(core); S.T.push_back({a, e, d}); S.tm.push_back(core); }
    long m = 90000 * dens; for (long i = 0; i < m; i++) { float z = 2 * g.f() - 1, f = 2 * PI * g.f(), s = sqrtf(1 - z * z); V q(s * cosf(f), s * sinf(f), z); if (z < -.7f) continue; V k = tuft(q.x * 4 + 3, q.y * 4 + q.z * 3, 1.3f), j(g.f() - .5f, g.f() - .5f, g.f() - .5f); strand(c + q * r * .97f, norm(q + k * .5f + j * .5f + V(0, -.08f, 0)), hs * (1.35f + .95f * g.f()), .026f + .012f * g.f(), 4, .20f, .06f, fur); } }
}

int main(int c, char **v) {
  Opt o; for (int i = 1; i + 1 < c; i += 2) o.m[v[i] + 2] = v[i + 1];
  if (FILE *f = fopen("/tmp/r3d/testo.raw", "rb")) { text.resize((size_t)TW * TH); if (fread(text.data(), 1, text.size(), f) != text.size()) text.clear(); fclose(f); }
  Scene S; auto metal = [](V b, float ax, float ay) { Mat m; m.base = b; m.metal = 1; m.ax = ax; m.ay = ay; return m; }; auto paint = [](V b, float r, float spec = .04f) { Mat m; m.base = b; m.ax = m.ay = r; m.spec = spec; return m; };
  int dark = o.f("chiaro", 0) > 0 ? 1 : 0;
  // metalli: satinato in tondo, come tornito
  int body = S.add(metal(dark ? V(.66f, .67f, .70f) : V(.235f, .24f, .262f), .15f, .38f));
  int edge = S.add(metal(dark ? V(.90f, .91f, .93f) : V(.62f, .635f, .67f), .10f, .16f));
  int black = S.add(paint(V(.012f, .012f, .014f), .30f, .045f)), satin = S.add(paint(V(.030f, .030f, .036f), .34f, .075f)), blade = S.add(paint(V(.052f, .052f, .062f), .30f, .09f)), deep = S.add(paint(V(.004f), .6f, .03f));
  Mat nm = paint(V(.013f, .013f, .016f), .36f, .05f); nm.tex = [](V p, V &n, Mat &m) { float t = letters(p.x, p.y, 20.35f, 22.75f); if (t > 0) { m.base = lerp(m.base, V(.78f, .79f, .82f), t); } }; int name = S.add(nm);
  int kind = o.f("festa", 0) > 0 ? 1 : (int)o.f("colori", 0); float glowk = o.f("luce", .55f);
  Mat st = paint(V(.5f), .5f); st.tex = [=](V p, V &, Mat &m) { V q = dusk(p.x, p.y, kind); m.base = q * .85f; m.emit = q * glowk; }; int strip = S.add(st);
  auto glass = [](V coat, float bare, V sigma = V(0)) { Mat m; m.k = GLASS; m.coat = coat; m.bare = bare; m.sigma = sigma; return m; };
  int ring = S.add(glass(V(.04f), 1));
  int g1 = S.add(glass(V(.026f, .044f, .120f), 0)), g2 = S.add(glass(V(.014f, .105f, .078f), 0)), g3 = S.add(glass(V(.130f, .060f, .020f), 0)), g4 = S.add(glass(V(.120f, .022f, .070f), 0));
  // ghiera: lobi larghi e tacche morbide, come le ghiere degli obiettivi e la forma "cookie" di Material 3
  int N = o.f("lobi", 12); double A = o.f("tacca", 1.7f), R = 32;
  Lobe lobe = [=](double a) { double q = N * (a - M_PI / 2) / 2, s = sin(q), k = o.m.count("tondi") ? 2.0 : 2.6, z = pow(fabs(s) + 1e-9, k); return array<double, 2>{-A * z, -A * k * pow(fabs(s) + 1e-9, k - 1) * (s < 0 ? -1 : 1) * cos(q) * N / 2}; };
  spin(S, turned({{R, -9, 0}, {R, 1.3, .35}, {R - 1.25, 2.75, 0}}), edge, 2880, lobe, 27.4, 31.0);
  spin(S, turned({{R - 1.25, 2.75, 0}, {27.75, 3.0, .12}, {27.45, 2.7, 0}}), body, 2880, lobe, 27.4, 31.0);
  spin(S, turned({{27.45, 2.7, 0}, {27.25, 2.5, .1}, {27.25, -.6, 0}}), edge, 1440);
  spin(S, turned({{27.25, -.6, .1}, {26.95, -.6, .1}, {26.95, .1, 0}}), deep, 720);
  // anello di vetro sopra la luce colorata
  double ri = o.f("ri", 24.55); spin(S, turned({{26.95, .1, 0}, {ri - .2, .1, 0}}), strip, 1440);
  { double r0 = ri, r1 = 26.8, z0 = .32, top = o.f("vetro", 2.75f); spin(S, turned({{r0, z0, .12}, {r1, z0, .3}, {r1, z0 + (top - z0) * .5, .7}, {r1 - .62, top, .75}, {r0 + .62, top, .75}, {r0, z0 + (top - z0) * .5, .7}, {r0, z0, 0}}, .15), ring, 1440); }
  // anello con il nome, poi il gradino verso la lente
  spin(S, turned({{ri - .2, .1, 0}, {ri - .2, 2.35, .25}, {18.95, 1.35, .1}}), name, 1440);
  spin(S, turned({{18.95, 1.35, 0}, {18.7, 1.1, .1}, {18.7, .2, .1}, {18.3, .2, .08}, {18.3, -1.2, 0}}), edge, 1440);
  auto grooves = [&](double r0, double z0, double r1, double z1, int n, double h, int mat) { vector<Pt> q; double lr = r1 - r0, lz = z1 - z0, l = hypot(lr, lz), nr = lz / l, nz = -lr / l; for (int i = 0; i <= n; i++) { double t = double(i) / n; q.push_back({r0 + lr * t, z0 + lz * t, .03}); if (i < n) { double u = t + .62 / n; q.push_back({r0 + lr * u + nr * h, z0 + lz * u + nz * h, .035}); } } q.front().f = 0; q.back().f = 0; spin(S, turned(q), mat, 900); };
  lens(S, 18.25, 4.9, 33, 1.1, 70, g1);
  spin(S, turned({{18.3, -1.2, 0}, {17.6, -1.6, .1}, {17.6, -3.0, .1}, {16.9, -3.0, 0}}), black, 900);
  grooves(16.9, -3.0, 13.2, -7.2, 9, .16, satin);
  spin(S, turned({{13.2, -7.2, 0}, {13.2, -7.9, .1}, {12.6, -7.9, 0}}), edge, 900);
  lens(S, 12.7, -5.6, 20, -9.4, 90, g2);
  spin(S, turned({{12.6, -7.9, 0}, {12.6, -11.0, .1}, {11.6, -11.0, 0}}), black, 900);
  grooves(11.6, -11.0, 8.8, -15.5, 7, .14, satin);
  lens(S, 8.9, -12.6, 13, -15.8, -60, g3);
  spin(S, turned({{8.8, -15.5, 0}, {8.8, -17.2, .1}}), black, 720);
  // diaframma a nove lamelle: ognuna è un pezzo a sé, con il bordo esatto che passa sopra quella accanto
  { const int B = 9, nq = 96, nt = 90; const double w = 2 * M_PI / B, r1 = 8.9, r0 = o.f("foro", 4.3f), side = r0 * cos(w / 2);
    auto hole = [&](double q) { double u = (min(1., max(0., q)) - .5) * w; return side / cos(u) * (1 + .035 * cos(u * B)); }; double d = hole(0) * cos(w / 2);
    auto P = [&](int i, double q, double t) { double r = hole(q) * (1 - t) + r1 * t, rl = hole(0) * (1 - t) + r1 * t, a = .3 + i * w + q * w - (acos(min(1., d / rl)) - w / 2) * .92; return V(r * cos(a), r * sin(a), -17.2 + .62 * q * q - .35 * t); };
    for (int i = 0; i < B; i++) { int base = S.P.size(); auto Q = [&](int k) { return -.10 + 1.10 * k / nq; };
      for (int j = 0; j <= nt; j++) for (int k = 0; k <= nq; k++) { double q = Q(k), t = double(j) / nt; S.P.push_back(P(i, q, t)); V d1 = P(i, q + 1e-3, t) - P(i, q - 1e-3, t), d2 = P(i, q, min(1., t + 1e-3)) - P(i, q, max(0., t - 1e-3)); V n = norm(cross(d1, d2)); if (n.z < 0) n = -n; S.N.push_back(n); }
      for (int j = 0; j < nt; j++) for (int k = 0; k < nq; k++) { int a = base + j * (nq + 1) + k, b = a + 1, c = a + nq + 1, e = c + 1; S.T.push_back({a, b, e}); S.tm.push_back(blade); S.T.push_back({a, e, c}); S.tm.push_back(blade); } } }
  lens(S, 7.4, -19.5, -26, -21.2, 40, g4);
  { Mat q = paint(V(.01f), .12f, .06f); q.tex = [](V p, V &, Mat &m) { float t = .5f + .5f * sinf(p.x * .8f + p.y * 1.1f); m.base = lerp(V(.010f, .018f, .050f), V(.040f, .012f, .045f), t); m.spec = .10f; }; int sensor = S.add(q); spin(S, turned({{8.8, -17.2, 0}, {8.8, -27, .2}, {0, -27, 0}}), sensor, 360); }
  if (o.f("festa", 0) > 0) hat(S, o);
  double t0 = omp_get_wtime(); S.build(); fprintf(stderr, "%zu triangoli, %zu fili, albero in %.1fs\n", S.T.size(), S.S.size(), omp_get_wtime() - t0);

  Lights L; float k = o.f("k", 1);
  L.add({-78, 104, 150}, {0, 0, 0}, 62, 44, V(1.0f, .985f, .96f) * (11.f * k), .5f, .15f);          // grande softbox in alto a sinistra
  L.add({128, 18, 46}, {0, 0, 0}, 12, 86, V(.80f, .90f, 1.0f) * (13.f * k), .7f);                    // striscia fredda a destra
  L.add({-132, -40, 40}, {0, 0, 0}, 10, 60, V(1.0f, .93f, .86f) * (6.f * k), .7f);                   // filo a sinistra
  L.add({30, -128, 74}, {0, 0, 0}, 70, 16, V(1.0f, .80f, .62f) * (5.f * k), .7f);                    // caldo da sotto
  L.add({0, 150, 30}, {0, 0, 0}, 100, 14, V(1.f) * (8.f * k), .7f);                                  // filo in alto
  L.add({58, -62, 175}, {0, 0, 0}, 20, 14, V(1.0f, .72f, .45f) * (5.f * k), .6f);                    // riflesso caldo piccolo
  L.add({-46, 176, 118}, {0, 0, 0}, 150, 58, V(.92f, .96f, 1.0f) * (1.5f * k), 1.0f);                    // cielo largo e tenue
  L.add({84, -150, 104}, {0, 0, 0}, 84, 40, V(1.0f, .86f, .70f) * (1.1f * k), 1.0f);                     // controcampo caldo
  L.amb = [](V d) { float u = .5f + .5f * d.y; return lerp(V(.020f, .021f, .026f), V(.060f, .064f, .075f), u); }; L.done();
  View w; w.px = o.f("px", 512); w.spp = o.f("spp", 32); w.w = o.f("w", 72); w.cx = o.f("cx", 0); w.cy = o.f("cy", 0); w.dist = o.f("dist", 150); w.seed = o.f("seed", 1); w.yaw = o.f("yaw", 0); w.pitch = o.f("pitch", 0);
  render(S, L, [](V p) { return V(-p.y, p.x, 0); }, w, o.s("out", "/tmp/r3d/a.raw"), o.f("clamp", 10));
}
