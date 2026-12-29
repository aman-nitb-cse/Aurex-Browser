import 'dart:convert';
import 'host_policy.dart';

enum DarkWebPreset {
  charcoal(
    id: 'charcoal',
    label: 'Charcoal',
    subtitle: 'Rich #181C22 · balanced dark',
    bgHex: '#181C22',
    surfaceHex: '#222730',
    cardHex: '#2B313D',
    borderHex: '#3C4454',
    textHex: '#F0F3F8',
    mutedHex: '#AAB4C4',
    linkHex: '#82C0FF',
    visitedHex: '#C4A5FF',
    selectionBgHex: '#2B5385',
    bgArgb: 0xFF181C22,
    accentArgb: 0xFF64A8FF,
  ),
  oled(
    id: 'oled',
    label: 'OLED Black',
    subtitle: 'True #000000 · crisp pitch black',
    bgHex: '#000000',
    surfaceHex: '#0A0B0E',
    cardHex: '#13161C',
    borderHex: '#252A36',
    textHex: '#F5F7FA',
    mutedHex: '#A2ABC0',
    linkHex: '#7CC0FF',
    visitedHex: '#C5A8FF',
    selectionBgHex: '#254C7D',
    bgArgb: 0xFF000000,
    accentArgb: 0xFF5E5CE6,
  ),
  sepia(
    id: 'sepia',
    label: 'Warm Reading',
    subtitle: 'Warm #1B150F · amber eye comfort',
    bgHex: '#1B150F',
    surfaceHex: '#261E16',
    cardHex: '#32271D',
    borderHex: '#4E3E2E',
    textHex: '#F6E7CF',
    mutedHex: '#CEB493',
    linkHex: '#F6BC6E',
    visitedHex: '#DDA580',
    selectionBgHex: '#5C4426',
    bgArgb: 0xFF1B150F,
    accentArgb: 0xFFFF9F0A,
  ),
  midnight(
    id: 'midnight',
    label: 'Midnight',
    subtitle: 'Deep cool navy slate',
    bgHex: '#0D1321',
    surfaceHex: '#131B2E',
    cardHex: '#1A243B',
    borderHex: '#2A3754',
    textHex: '#EBF0FA',
    mutedHex: '#9BA9C4',
    linkHex: '#7EC8FF',
    visitedHex: '#BCA0FF',
    selectionBgHex: '#244A7A',
    bgArgb: 0xFF0D1321,
    accentArgb: 0xFF38BDF8,
  ),
  softDim(
    id: 'softDim',
    label: 'Soft Dim',
    subtitle: 'Gentle low-contrast gray',
    bgHex: '#1C1F26',
    surfaceHex: '#232730',
    cardHex: '#2B303B',
    borderHex: '#3B4252',
    textHex: '#E8ECF2',
    mutedHex: '#A7B0C0',
    linkHex: '#82C4FF',
    visitedHex: '#C0A4FF',
    selectionBgHex: '#2F5582',
    bgArgb: 0xFF1C1F26,
    accentArgb: 0xFF8E9AAF,
  );

  final String id;
  final String label;
  final String subtitle;
  final String bgHex;
  final String surfaceHex;
  final String cardHex;
  final String borderHex;
  final String textHex;
  final String mutedHex;
  final String linkHex;
  final String visitedHex;
  final String selectionBgHex;
  final int bgArgb;
  final int accentArgb;

  const DarkWebPreset({
    required this.id,
    required this.label,
    required this.subtitle,
    required this.bgHex,
    required this.surfaceHex,
    required this.cardHex,
    required this.borderHex,
    required this.textHex,
    required this.mutedHex,
    required this.linkHex,
    required this.visitedHex,
    required this.selectionBgHex,
    required this.bgArgb,
    required this.accentArgb,
  });

  static DarkWebPreset fromId(String? raw) {
    final clean = (raw ?? '').trim().toLowerCase();
    for (final p in values) {
      if (p.id.toLowerCase() == clean) return p;
    }
    return DarkWebPreset.charcoal;
  }
}

enum DarkWebMode {
  smart('smart', 'Smart Dynamic', 'Semantic surfaces + crisp text + intact layout'),
  filter('filter', 'Filter+', 'Instant GPU invert with media protection'),
  nativeOnly('nativeOnly', 'Native Only', 'Signals dark preference without rewriting CSS'),
  off('off', 'Off', 'Keep original light website appearance');

  final String id;
  final String label;
  final String subtitle;
  const DarkWebMode(this.id, this.label, this.subtitle);

  static DarkWebMode fromId(String? raw, {DarkWebMode fallback = DarkWebMode.smart}) {
    final clean = (raw ?? '').trim().toLowerCase();
    for (final m in values) {
      if (m.id.toLowerCase() == clean) return m;
    }
    return fallback;
  }
}

enum DarkWebSchedule {
  always('always', 'Always on', 'Apply whenever dark websites is enabled'),
  followApp('followApp', 'Follow app theme', 'Active only when Aurex is in dark theme'),
  customHours('customHours', 'Scheduled', 'Automatically active during chosen night hours');

  final String id;
  final String label;
  final String subtitle;
  const DarkWebSchedule(this.id, this.label, this.subtitle);

  static DarkWebSchedule fromId(String? raw) {
    final clean = (raw ?? '').trim().toLowerCase();
    for (final s in values) {
      if (s.id.toLowerCase() == clean) return s;
    }
    return DarkWebSchedule.always;
  }
}

class DarkSiteRule {
  final DarkWebMode? mode;
  final DarkWebPreset? preset;
  final double? brightness;
  final double? contrast;
  final double? sepia;
  final double? imageBrightness;

  const DarkSiteRule({
    this.mode,
    this.preset,
    this.brightness,
    this.contrast,
    this.sepia,
    this.imageBrightness,
  });

  bool get isEmpty =>
      mode == null &&
      preset == null &&
      brightness == null &&
      contrast == null &&
      sepia == null &&
      imageBrightness == null;

  DarkSiteRule copyWith({
    DarkWebMode? mode,
    bool clearMode = false,
    DarkWebPreset? preset,
    bool clearPreset = false,
    double? brightness,
    bool clearBrightness = false,
    double? contrast,
    bool clearContrast = false,
    double? sepia,
    bool clearSepia = false,
    double? imageBrightness,
    bool clearImageBrightness = false,
  }) =>
      DarkSiteRule(
        mode: clearMode ? null : (mode ?? this.mode),
        preset: clearPreset ? null : (preset ?? this.preset),
        brightness: clearBrightness ? null : (brightness ?? this.brightness),
        contrast: clearContrast ? null : (contrast ?? this.contrast),
        sepia: clearSepia ? null : (sepia ?? this.sepia),
        imageBrightness: clearImageBrightness ? null : (imageBrightness ?? this.imageBrightness),
      );

  Map<String, dynamic> toJson() => {
        if (mode != null) 'mode': mode!.id,
        if (preset != null) 'preset': preset!.id,
        if (brightness != null) 'brightness': brightness,
        if (contrast != null) 'contrast': contrast,
        if (sepia != null) 'sepia': sepia,
        if (imageBrightness != null) 'imageBrightness': imageBrightness,
      };

  factory DarkSiteRule.fromJson(Map<String, dynamic> m) => DarkSiteRule(
        mode: m['mode'] is String ? DarkWebMode.fromId(m['mode'] as String) : null,
        preset: m['preset'] is String ? DarkWebPreset.fromId(m['preset'] as String) : null,
        brightness: (m['brightness'] as num?)?.toDouble().clamp(0.70, 1.20),
        contrast: (m['contrast'] as num?)?.toDouble().clamp(0.85, 1.30),
        sepia: (m['sepia'] as num?)?.toDouble().clamp(0.0, 0.45),
        imageBrightness: (m['imageBrightness'] as num?)?.toDouble().clamp(0.60, 1.00),
      );
}

class DarkWebConfig {
  final DarkWebPreset preset;
  final DarkWebMode mode;
  final DarkWebSchedule schedule;
  final int scheduleStartMin;
  final int scheduleEndMin;
  final double brightness;
  final double contrast;
  final double sepia;
  final double grayscale;
  final double imageBrightness;
  final bool textBoost;
  final bool boldText;
  final bool dimImages;
  final bool autoSkipDark;
  final bool invertDarkIcons;
  final Map<String, DarkSiteRule> siteRules;

  const DarkWebConfig({
    this.preset = DarkWebPreset.charcoal,
    this.mode = DarkWebMode.smart,
    this.schedule = DarkWebSchedule.always,
    this.scheduleStartMin = 20 * 60,
    this.scheduleEndMin = 7 * 60,
    this.brightness = 1.00,
    this.contrast = 1.05,
    this.sepia = 0.04,
    this.grayscale = 0.00,
    this.imageBrightness = 0.90,
    this.textBoost = true,
    this.boldText = false,
    this.dimImages = true,
    this.autoSkipDark = true,
    this.invertDarkIcons = true,
    this.siteRules = const {},
  });

  static const defaults = DarkWebConfig();

  DarkWebConfig copyWith({
    DarkWebPreset? preset,
    DarkWebMode? mode,
    DarkWebSchedule? schedule,
    int? scheduleStartMin,
    int? scheduleEndMin,
    double? brightness,
    double? contrast,
    double? sepia,
    double? grayscale,
    double? imageBrightness,
    bool? textBoost,
    bool? boldText,
    bool? dimImages,
    bool? autoSkipDark,
    bool? invertDarkIcons,
    Map<String, DarkSiteRule>? siteRules,
  }) =>
      DarkWebConfig(
        preset: preset ?? this.preset,
        mode: mode ?? this.mode,
        schedule: schedule ?? this.schedule,
        scheduleStartMin: (scheduleStartMin ?? this.scheduleStartMin).clamp(0, 1439),
        scheduleEndMin: (scheduleEndMin ?? this.scheduleEndMin).clamp(0, 1439),
        brightness: (brightness ?? this.brightness).clamp(0.70, 1.20),
        contrast: (contrast ?? this.contrast).clamp(0.85, 1.30),
        sepia: (sepia ?? this.sepia).clamp(0.0, 0.45),
        grayscale: (grayscale ?? this.grayscale).clamp(0.0, 1.0),
        imageBrightness: (imageBrightness ?? this.imageBrightness).clamp(0.60, 1.0),
        textBoost: textBoost ?? this.textBoost,
        boldText: boldText ?? this.boldText,
        dimImages: dimImages ?? this.dimImages,
        autoSkipDark: autoSkipDark ?? this.autoSkipDark,
        invertDarkIcons: invertDarkIcons ?? this.invertDarkIcons,
        siteRules: siteRules ?? this.siteRules,
      );

  bool isScheduledActiveNow({required bool appIsDark, DateTime? now}) {
    switch (schedule) {
      case DarkWebSchedule.always:
        return true;
      case DarkWebSchedule.followApp:
        return appIsDark;
      case DarkWebSchedule.customHours:
        final dt = now ?? DateTime.now();
        final cur = dt.hour * 60 + dt.minute;
        if (scheduleStartMin == scheduleEndMin) return true;
        if (scheduleStartMin < scheduleEndMin) {
          return cur >= scheduleStartMin && cur < scheduleEndMin;
        }
        return cur >= scheduleStartMin || cur < scheduleEndMin;
    }
  }

  static String formatMinutes(int mins) {
    final clamped = mins.clamp(0, 1439);
    final hh = (clamped ~/ 60).toString().padLeft(2, '0');
    final mm = (clamped % 60).toString().padLeft(2, '0');
    return '$hh:$mm';
  }

  Map<String, dynamic> toJson() => {
        'preset': preset.id,
        'mode': mode.id,
        'schedule': schedule.id,
        'scheduleStartMin': scheduleStartMin,
        'scheduleEndMin': scheduleEndMin,
        'brightness': brightness,
        'contrast': contrast,
        'sepia': sepia,
        'grayscale': grayscale,
        'imageBrightness': imageBrightness,
        'textBoost': textBoost,
        'boldText': boldText,
        'dimImages': dimImages,
        'autoSkipDark': autoSkipDark,
        'invertDarkIcons': invertDarkIcons,
        if (siteRules.isNotEmpty)
          'siteRules': {
            for (final e in siteRules.entries)
              if (!e.value.isEmpty) e.key: e.value.toJson(),
          },
      };

  factory DarkWebConfig.fromJson(Map<String, dynamic> m) {
    final rawRules = m['siteRules'];
    final rules = <String, DarkSiteRule>{};
    if (rawRules is Map) {
      rawRules.forEach((k, v) {
        if (k is String && k.isNotEmpty && v is Map) {
          final parsed = DarkSiteRule.fromJson(Map<String, dynamic>.from(v));
          if (!parsed.isEmpty) rules[k] = parsed;
        }
      });
    }
    return DarkWebConfig(
      preset: DarkWebPreset.fromId(m['preset'] as String?),
      mode: DarkWebMode.fromId(m['mode'] as String?),
      schedule: DarkWebSchedule.fromId(m['schedule'] as String?),
      scheduleStartMin: ((m['scheduleStartMin'] as num?)?.toInt() ?? 20 * 60).clamp(0, 1439),
      scheduleEndMin: ((m['scheduleEndMin'] as num?)?.toInt() ?? 7 * 60).clamp(0, 1439),
      brightness: ((m['brightness'] as num?)?.toDouble() ?? 1.00).clamp(0.70, 1.20),
      contrast: ((m['contrast'] as num?)?.toDouble() ?? 1.05).clamp(0.85, 1.30),
      sepia: ((m['sepia'] as num?)?.toDouble() ?? 0.04).clamp(0.0, 0.45),
      grayscale: ((m['grayscale'] as num?)?.toDouble() ?? 0.00).clamp(0.0, 1.0),
      imageBrightness: ((m['imageBrightness'] as num?)?.toDouble() ?? 0.90).clamp(0.60, 1.0),
      textBoost: (m['textBoost'] as bool?) ?? true,
      boldText: (m['boldText'] as bool?) ?? false,
      dimImages: (m['dimImages'] as bool?) ?? true,
      autoSkipDark: (m['autoSkipDark'] as bool?) ?? true,
      invertDarkIcons: (m['invertDarkIcons'] as bool?) ?? true,
      siteRules: rules,
    );
  }
}

class DarkEngine {
  static const Set<String> exactNativeDarkHosts = {
    'google.com', 'google.co.in', 'gemini.google.com',
    'mail.google.com', 'keep.google.com', 'calendar.google.com',
    'contacts.google.com', 'photos.google.com', 'drive.google.com',
  };

  static const Set<String> nativeDarkHosts = {
    'youtube.com', 'youtu.be', 'music.youtube.com',
    'github.com', 'gist.github.com', 'gitlab.com', 'codeberg.org',
    'reddit.com', 'x.com', 'twitter.com', 'bsky.app',
    'chatgpt.com', 'openai.com', 'claude.ai', 'perplexity.ai',
    'discord.com', 'twitch.tv', 'spotify.com', 'soundcloud.com',
    'netflix.com', 'primevideo.com', 'hotstar.com', 'jiocinema.com', 'crunchyroll.com',
    'duckduckgo.com', 'bing.com', 'search.brave.com',
    'stackoverflow.com', 'developer.mozilla.org', 'developer.android.com', 'kotlinlang.org', 'dart.dev', 'pub.dev', 'flutter.dev',
    'huggingface.co', 'deepseek.com', 'grok.com', 'x.ai', 'threads.net', 'instagram.com',
    'notion.so', 'figma.com', 'linear.app', 'vercel.com', 'proton.me', 'steampowered.com',
    'web.whatsapp.com', 'web.telegram.org', 'telegram.org',
    'imdb.com', 'lichess.org', 'chess.com',
  };

  static const Set<String> exactReloadOnFlipHosts = {'google.com', 'google.co.in'};

  static const Set<String> reloadOnFlipHosts = {
    'youtube.com', 'github.com',
    'duckduckgo.com', 'bing.com', 'reddit.com',
  };

  static String hostKey(String? host) {
    var h = HostPolicy.extractHostFast(host);
    if (h.startsWith('www.')) h = h.substring(4);
    if (h.startsWith('m.')) h = h.substring(2);
    return h;
  }

  static bool isNativeHost(String? host) {
    final h = hostKey(host);
    if (h.isEmpty) return false;
    if (exactNativeDarkHosts.contains(h)) return true;
    for (final d in nativeDarkHosts) {
      if (h == d || h.endsWith('.$d')) return true;
    }
    return false;
  }

  static bool needsReloadOnFlip(String? host) {
    final h = hostKey(host);
    if (h.isEmpty) return false;
    if (exactReloadOnFlipHosts.contains(h)) return true;
    for (final d in reloadOnFlipHosts) {
      if (h == d || h.endsWith('.$d')) return true;
    }
    return false;
  }

  static DarkWebPreset effectivePresetFor(String? host, DarkWebConfig config, {DarkSiteRule? siteOverride}) {
    final rule = siteOverride ?? config.siteRules[hostKey(host)];
    return rule?.preset ?? config.preset;
  }

  static String buildConfigJson(
    String? host, {
    required bool darkEnabled,
    DarkWebConfig config = DarkWebConfig.defaults,
    DarkSiteRule? siteOverride,
  }) {
    final rawHost = HostPolicy.extractHostFast(host);
    if (HostPolicy.isHandsOffHost(rawHost)) {
      return '{"on":false,"light":false,"mode":"off","nativeDark":false}';
    }
    final rule = siteOverride ?? config.siteRules[hostKey(rawHost)];
    final effMode = !darkEnabled
        ? DarkWebMode.off
        : (rule?.mode ?? config.mode);
    final isOn = darkEnabled && effMode != DarkWebMode.off;
    final preset = rule?.preset ?? config.preset;
    final brightness = (rule?.brightness ?? config.brightness).clamp(0.70, 1.20);
    final contrast = (rule?.contrast ?? config.contrast).clamp(0.85, 1.30);
    final rawSepia = (rule?.sepia ?? config.sepia).clamp(0.0, 0.45);
    final sepia = preset == DarkWebPreset.sepia
        ? (rawSepia < 0.28 ? 0.28 : rawSepia)
        : (preset == DarkWebPreset.oled && rawSepia <= 0.05 ? 0.0 : rawSepia);
    final grayscale = config.grayscale.clamp(0.0, 1.0);
    final imgDim = (rule?.imageBrightness ?? config.imageBrightness).clamp(0.60, 1.0);
    final forceOverride = rule?.mode == DarkWebMode.filter;
    final nativeHost = isOn &&
        (effMode == DarkWebMode.nativeOnly ||
            (config.autoSkipDark && !forceOverride && isNativeHost(rawHost)));

    return jsonEncode({
      'on': isOn,
      'light': !isOn,
      'mode': effMode.id,
      'nativeDark': nativeHost,
      'autoSkip': config.autoSkipDark && !forceOverride,
      'preset': preset.id,
      'bg': preset.bgHex,
      'sf': preset.surfaceHex,
      'cd': preset.cardHex,
      'bd': preset.borderHex,
      'fg': preset.textHex,
      'mu': preset.mutedHex,
      'lk': preset.linkHex,
      'vl': preset.visitedHex,
      'sel': preset.selectionBgHex,
      'br': double.parse(brightness.toStringAsFixed(2)),
      'ct': double.parse(contrast.toStringAsFixed(2)),
      'sp': double.parse(sepia.toStringAsFixed(2)),
      'gs': double.parse(grayscale.toStringAsFixed(2)),
      'img': config.dimImages ? double.parse(imgDim.toStringAsFixed(2)) : 1.0,
      'tb': config.textBoost,
      'bt': config.boldText,
      'ii': config.invertDarkIcons,
    });
  }

  static String fastApplyJs(String cfgJson) =>
      '(function(){try{if(window.__aurexDarkApply){window.__aurexDarkApply($cfgJson);return 1;}}catch(e){}return 0;})()';

  static String applyJs(String cfgJson) => '$js\n;window.__aurexDarkApply&&window.__aurexDarkApply($cfgJson);';

  static const String js = r'''(function(){
try{
 if(window!==window.top)return;
 var SID='__ax_notte';
 var VID='__ax_notte_vars';
 var RID='__ax_notte_rules';
 var PID='__ax_notte_promo';
 var TID='__ax_notte_tint';
 var ATTR='data-ax-d';
 var origMap=typeof WeakMap==='function'?new WeakMap():null;
 var promoSheets=typeof WeakSet==='function'?new WeakSet():null;
 var suppressedMedia=typeof WeakMap==='function'?new WeakMap():null;
 var suppressedRules=[];
 var touched=[];
 var mo=null;
 var moQueued=false;
 var moPending=[];
 var moNativeTimer=0;
 var rafId=0;
 var preDropTimer=0;
 var lateRemapTimer=0;
 var nativeCheckTimer=0;
 var scrollTimer=0;
 var scrollHooked=false;
 var focusHooked=false;
 var isApplying=false;
 var origMM=window.matchMedia?window.matchMedia.bind(window):null;
 var st={
  on:false,light:false,mode:'smart',nativeDark:false,nativeFallback:false,autoSkip:true,autoNative:false,
  preset:'charcoal',
  bg:'#121418',sf:'#1A1E26',cd:'#222732',bd:'#303846',
  fg:'#EAEFF5',mu:'#A5B0C2',lk:'#78BEFF',vl:'#BFA0FF',sel:'#2B5385',
  br:1,ct:1.05,sp:0.04,gs:0,img:0.9,tb:true,bt:false,ii:true
 };
 var NAMED_LIGHT={
  white:[255,255,255],snow:[255,250,250],ivory:[255,255,240],ghostwhite:[248,248,255],
  whitesmoke:[245,245,245],floralwhite:[255,250,240],aliceblue:[240,248,255],mintcream:[245,255,250],
  azure:[240,255,255],lavender:[230,230,250],seashell:[255,245,238],beige:[245,245,220],
  oldlace:[253,245,230],linen:[250,240,230],cornsilk:[255,248,220],honeydew:[240,255,240],
  lavenderblush:[255,240,245],mistyrose:[255,228,225],gainsboro:[220,220,220],lightgray:[211,211,211],
  lightgrey:[211,211,211],silver:[192,192,192]
 };
 function hexToRgb(h){if(!h||h.charAt(0)!=='#')return [18,20,24];var v=parseInt(h.slice(1),16);return [(v>>16)&255,(v>>8)&255,v&255];}
 function clamp(x,a,b){return x<a?a:(x>b?b:x);}
 function mixRgb(a,b,t){return [Math.round(a[0]+(b[0]-a[0])*t),Math.round(a[1]+(b[1]-a[1])*t),Math.round(a[2]+(b[2]-a[2])*t)];}
 function toRgbStr(r,g,b,a){return (a!==undefined&&a<0.999)?('rgba('+r+','+g+','+b+','+a.toFixed(2)+')'):('rgb('+r+','+g+','+b+')');}
 function srgbLin(c){c/=255;return c<=0.03928?c/12.92:Math.pow((c+0.055)/1.055,2.4);}
 function relLum(r,g,b){return 0.2126*srgbLin(r)+0.7152*srgbLin(g)+0.0722*srgbLin(b);}
 function contrastRatio(c1,c2){
  var l1=relLum(c1.r!==undefined?c1.r:c1[0],c1.g!==undefined?c1.g:c1[1],c1.b!==undefined?c1.b:c1[2]);
  var l2=relLum(c2.r!==undefined?c2.r:c2[0],c2.g!==undefined?c2.g:c2[1],c2.b!==undefined?c2.b:c2[2]);
  var hi=Math.max(l1,l2),lo=Math.min(l1,l2);
  return (hi+0.05)/(lo+0.05);
 }
 function gradeRgb(rgb,br,ct,sp,gs,isBg){
  if(isBg&&st.preset==='oled'&&rgb[0]===0&&rgb[1]===0&&rgb[2]===0)return [0,0,0];
  var r=rgb[0]/255,g=rgb[1]/255,b=rgb[2]/255;
  var cf=isBg?(1+(ct-1)*0.45):ct;
  r=(r-0.5)*cf+0.5;g=(g-0.5)*cf+0.5;b=(b-0.5)*cf+0.5;
  var bf=isBg?(1+(br-1)*0.7):br;
  r*=bf;g*=bf;b*=bf;
  var effSp=st.preset==='sepia'?Math.max(sp*0.72,0.16):(st.preset==='oled'&&sp<=0.05?0:sp);
  if(effSp>0.005){var sr=r*0.393+g*0.769+b*0.189,sg=r*0.349+g*0.686+b*0.168,sb=r*0.272+g*0.534+b*0.131;r=r+(sr-r)*effSp;g=g+(sg-g)*effSp;b=b+(sb-b)*effSp;}
  if(gs>0.005){var l=0.2126*r+0.7152*g+0.0722*b;r=r+(l-r)*gs;g=g+(l-g)*gs;b=b+(l-b)*gs;}
  return [clamp(Math.round(r*255),0,255),clamp(Math.round(g*255),0,255),clamp(Math.round(b*255),0,255)];
 }
 function rgbToHsl(r,g,b){
  r/=255;g/=255;b/=255;var mx=Math.max(r,g,b),mn=Math.min(r,g,b),l=(mx+mn)/2,h=0,s=0;
  if(mx!==mn){var d=mx-mn;s=l>0.5?d/(2-mx-mn):d/(mx+mn);if(mx===r)h=(g-b)/d+(g<b?6:0);else if(mx===g)h=(b-r)/d+2;else h=(r-g)/d+4;h/=6;}
  return [h,s,l];
 }
 function hslToRgb(h,s,l){
  if(s===0){var v=Math.round(l*255);return [v,v,v];}
  function q(p,t,x){if(x<0)x+=1;if(x>1)x-=1;if(x<1/6)return p+(t-p)*6*x;if(x<1/2)return t;if(x<2/3)return p+(t-p)*(2/3-x)*6;return p;}
  var t=l<0.5?l*(1+s):l+s-l*s,p=2*l-t;
  return [Math.round(q(p,t,h+1/3)*255),Math.round(q(p,t,h)*255),Math.round(q(p,t,h-1/3)*255)];
 }
 function linToSrgb255(v){v=clamp(v,0,1);return Math.round((v<=0.0031308?12.92*v:1.055*Math.pow(v,1/2.4)-0.055)*255);}
 function parseAlpha(s){if(s===undefined||s==='')return 1;return s.indexOf('%')>=0?(parseFloat(s)/100):parseFloat(s);}
 function parseCol(s){
  if(!s||s==='transparent'||s==='none')return null;
  var m=s.match(/rgba?\(\s*([\d.]+%?)[,\s]+([\d.]+%?)[,\s]+([\d.]+%?)(?:\s*[,\/]\s*([\d.]+%?))?\s*\)/i);
  if(m){
   var a=parseAlpha(m[4]);if(a<0.04)return null;
   var r=Math.round(m[1].indexOf('%')>=0?parseFloat(m[1])*2.55:+m[1]);
   var g=Math.round(m[2].indexOf('%')>=0?parseFloat(m[2])*2.55:+m[2]);
   var b=Math.round(m[3].indexOf('%')>=0?parseFloat(m[3])*2.55:+m[3]);
   return {r:clamp(r,0,255),g:clamp(g,0,255),b:clamp(b,0,255),a:a,lum:(0.2126*r+0.7152*g+0.0722*b)/255};
  }
  var cm=s.match(/color\(\s*(?:srgb|display-p3|a98-rgb|rec2020)\s+([\d.eE+-]+%?)[\s]+([\d.eE+-]+%?)[\s]+([\d.eE+-]+%?)(?:\s*\/\s*([\d.]+%?))?\s*\)/i);
  if(cm){
   var ca=parseAlpha(cm[4]);if(ca<0.04)return null;
   var cr=Math.round(clamp(cm[1].indexOf('%')>=0?parseFloat(cm[1])/100:+cm[1],0,1)*255);
   var cg=Math.round(clamp(cm[2].indexOf('%')>=0?parseFloat(cm[2])/100:+cm[2],0,1)*255);
   var cb=Math.round(clamp(cm[3].indexOf('%')>=0?parseFloat(cm[3])/100:+cm[3],0,1)*255);
   return {r:cr,g:cg,b:cb,a:ca,lum:(0.2126*cr+0.7152*cg+0.0722*cb)/255};
  }
  var ok=s.match(/ok(lch|lab)\(\s*([\d.eE+-]+%?)[\s]+([\d.eE+-]+%?)[\s]+([\d.eE+-]+(?:deg|rad|turn|%)?)(?:\s*\/\s*([\d.]+%?))?\s*\)/i);
  if(ok){
   var oa=parseAlpha(ok[5]);if(oa<0.04)return null;
   var L=ok[2].indexOf('%')>=0?parseFloat(ok[2])/100:+ok[2];
   var oa1,ob1;
   if(ok[1].toLowerCase()==='lch'){
    var C=ok[3].indexOf('%')>=0?parseFloat(ok[3])*0.004:+ok[3];
    var hStr=ok[4].toLowerCase(),hRad=parseFloat(hStr);
    if(hStr.indexOf('turn')>=0)hRad*=Math.PI*2;else if(hStr.indexOf('rad')<0)hRad*=Math.PI/180;
    oa1=C*Math.cos(hRad);ob1=C*Math.sin(hRad);
   }else{
    oa1=ok[3].indexOf('%')>=0?parseFloat(ok[3])*0.004:+ok[3];
    ob1=ok[4].indexOf('%')>=0?parseFloat(ok[4])*0.004:+ok[4];
   }
   var l_=L+0.3963377774*oa1+0.2158037573*ob1;
   var m_=L-0.1055613458*oa1-0.0638541728*ob1;
   var s_=L-0.0894841775*oa1-1.2914855480*ob1;
   var l3=l_*l_*l_,m3=m_*m_*m_,s3=s_*s_*s_;
   var or=linToSrgb255(4.0767416621*l3-3.3077115913*m3+0.2309699292*s3);
   var og=linToSrgb255(-1.2684380046*l3+2.6097574011*m3-0.3413193965*s3);
   var ob=linToSrgb255(-0.0041960863*l3-0.7034186147*m3+1.7076147010*s3);
   return {r:or,g:og,b:ob,a:oa,lum:(0.2126*or+0.7152*og+0.0722*ob)/255};
  }
  return null;
 }
 function parseAnyColor(s){
  if(!s)return null;
  var t=s.trim().toLowerCase();
  if(NAMED_LIGHT[t]){var nl=NAMED_LIGHT[t];return {r:nl[0],g:nl[1],b:nl[2],a:1,lum:(0.2126*nl[0]+0.7152*nl[1]+0.0722*nl[2])/255};}
  if(t.charAt(0)==='#'){
   var hx=t.slice(1);
   if(hx.length===3)hx=hx[0]+hx[0]+hx[1]+hx[1]+hx[2]+hx[2];
   else if(hx.length===4)hx=hx[0]+hx[0]+hx[1]+hx[1]+hx[2]+hx[2]+hx[3]+hx[3];
   if((hx.length===6||hx.length===8)&&/^[0-9a-f]+$/.test(hx)){
    var r=parseInt(hx.slice(0,2),16),g=parseInt(hx.slice(2,4),16),b=parseInt(hx.slice(4,6),16);
    var a=hx.length===8?(parseInt(hx.slice(6,8),16)/255):1;
    if(a<0.04)return null;
    return {r:r,g:g,b:b,a:a,lum:(0.2126*r+0.7152*g+0.0722*b)/255};
   }
  }
  var hm=t.match(/hsla?\(\s*([\d.]+)(?:deg)?[,\s]+([\d.]+)%[,\s]+([\d.]+)%(?:\s*[,\/]\s*([\d.]+%?))?\s*\)/);
  if(hm){
   var a2=1;
   if(hm[4]!==undefined){a2=hm[4].indexOf('%')>=0?(parseFloat(hm[4])/100):parseFloat(hm[4]);}
   if(a2<0.04)return null;
   var rgb=hslToRgb(((+hm[1])%360+360)%360/360,clamp(+hm[2]/100,0,1),clamp(+hm[3]/100,0,1));
   return {r:rgb[0],g:rgb[1],b:rgb[2],a:a2,lum:(0.2126*rgb[0]+0.7152*rgb[1]+0.0722*rgb[2])/255};
  }
  return parseCol(t);
 }
 function getPalette(){
  return {
   bg:gradeRgb(hexToRgb(st.bg),st.br,st.ct,st.sp,st.gs,true),
   sf:gradeRgb(hexToRgb(st.sf),st.br,st.ct,st.sp,st.gs,true),
   cd:gradeRgb(hexToRgb(st.cd),st.br,st.ct,st.sp,st.gs,true),
   bd:gradeRgb(hexToRgb(st.bd),st.br,st.ct,st.sp,st.gs,true),
   fg:gradeRgb(hexToRgb(st.fg),st.br,st.tb?Math.max(st.ct,1.06):st.ct,st.sp,st.gs,false),
   mu:gradeRgb(hexToRgb(st.mu),st.br,st.ct,st.sp,st.gs,false)
  };
 }
 function hookMatchMedia(){
  window.__axWantScheme=st.on?'dark':(st.light?'light':'');
  if(window.__axMatchMediaHooked||!origMM)return;
  window.__axMatchMediaHooked=true;
  window.matchMedia=function(q){
   var res=origMM(q);
   if(typeof q==='string'&&/prefers-color-scheme/i.test(q)){
    var w=window.__axWantScheme;
    if(w==='dark'||w==='light'){
     var m=(w==='dark'&&/dark/i.test(q))||(w==='light'&&/light/i.test(q));
     try{return Object.create(res,{matches:{get:function(){return m;},enumerable:true},media:{get:function(){return q;},enumerable:true},onchange:{value:null,writable:true},addListener:{value:function(){}},removeListener:{value:function(){}},addEventListener:{value:function(){}},removeEventListener:{value:function(){}},dispatchEvent:{value:function(){return false;}}});}catch(e){}
    }
   }
   return res;
  };
 }
 function syncWikiTheme(){
  var h=(location.hostname||'').toLowerCase();
  if(!/(?:^|\.)(wikipedia|wiktionary|wikimedia|wikiquote|wikibooks|wikisource|wikinews|wikiversity|wikivoyage)\.org$/.test(h))return;
  var de=document.documentElement;if(!de||!de.classList)return;
  if(st.on){
   de.classList.remove('skin-theme-clientpref-day','skin-theme-clientpref-os');
   de.classList.add('skin-theme-clientpref-night');
  }else if(st.light){
   de.classList.remove('skin-theme-clientpref-night','skin-theme-clientpref-os');
   de.classList.add('skin-theme-clientpref-day');
  }
 }
 function setStyleEl(id,css){
  var el=document.getElementById(id);
  if(!css){if(el)el.remove();return;}
  if(!el){el=document.createElement('style');el.id=id;(document.head||document.documentElement).appendChild(el);}
  if(el.textContent!==css)el.textContent=css;
 }
 function setCss(css){setStyleEl(SID,css);}
 function setTintOverlay(on,sp,gs){
  var el=document.getElementById(TID);
  var wantWarm=on&&st.preset==='sepia';
  var wantGs=on&&gs>0.02;
  if(!wantWarm&&!wantGs){if(el)el.remove();return;}
  if(!el){el=document.createElement('div');el.id=TID;el.setAttribute('aria-hidden','true');el.style.cssText='position:fixed!important;inset:0!important;pointer-events:none!important;z-index:2147483646!important;';(document.documentElement||document.body).appendChild(el);}
  if(wantWarm){
   var a=clamp(0.11+Math.max(sp,0.22)*0.22,0.14,0.22);
   el.style.backgroundColor='rgba(255,196,120,'+a.toFixed(2)+')';
   el.style.mixBlendMode='multiply';
  }else{
   el.style.backgroundColor='transparent';
   el.style.mixBlendMode='normal';
  }
  var f=wantGs?('grayscale('+gs.toFixed(2)+')'):'none';
  el.style.backdropFilter=f;el.style.webkitBackdropFilter=f;
 }
 function hasPendingSheets(){
  if(document.readyState==='loading')return true;
  try{
   var links=document.querySelectorAll('link[rel="stylesheet"]');
   for(var i=0;i<links.length;i++){if(!links[i].sheet&&!links[i].disabled)return true;}
  }catch(e){}
  return false;
 }
 function dropPreDark(){
  if(preDropTimer){clearTimeout(preDropTimer);preDropTimer=0;}
  var pre=document.getElementById('__ax_pre_dark');
  if(pre)pre.remove();
  try{if(window.__axPreDarkSheet){window.__axPreDarkSheet.disabled=true;window.__axPreDarkSheet.replaceSync('');}}catch(e){}
 }
 function withPreDisabled(fn){
  var pre=document.getElementById('__ax_pre_dark');
  var psh=window.__axPreDarkSheet||null;
  var was=pre?pre.disabled:false;
  var pshWas=psh?psh.disabled:false;
  try{if(pre)pre.disabled=true;if(psh)psh.disabled=true;return fn();}
  finally{if(pre&&pre.parentNode)pre.disabled=was;if(psh)psh.disabled=pshWas;}
 }
 function suppressDarkCss(){
  if(st.on&&st.mode!=='off')return;
  try{
   var nodes=document.querySelectorAll('link[rel="stylesheet"][media],style[media]');
   for(var n=0;n<nodes.length;n++){
    var nd=nodes[n];
    var mt=nd.getAttribute('media')||'';
    if(/prefers-color-scheme\s*:\s*dark/i.test(mt)&&!nd.hasAttribute('data-ax-orig-media')){
     nd.setAttribute('data-ax-orig-media',mt);
     nd.setAttribute('media','not all');
    }
   }
  }catch(e){}
  var sheets=document.styleSheets;
  if(!sheets||!sheets.length)return;
  function walkRules(rules){
   if(!rules)return;
   for(var j=0;j<rules.length;j++){
    var r=rules[j];
    if(!r)continue;
    if(r.type===4&&r.media){
     var mText=r.media.mediaText||r.conditionText||'';
     if(/prefers-color-scheme\s*:\s*dark/i.test(mText)&&(!suppressedMedia||!suppressedMedia.has(r))){
      try{
       if(suppressedMedia)suppressedMedia.set(r,mText);
       suppressedRules.push(r);
       r.media.mediaText='not all';
      }catch(e){}
      continue;
     }
    }
    if(r.cssRules&&r.cssRules.length)walkRules(r.cssRules);
   }
  }
  for(var i=0;i<sheets.length;i++){
   var sh=sheets[i];
   try{
    if(!sh||sh.disabled)continue;
    var ow=sh.ownerNode;
    if(ow&&(ow.id===SID||ow.id===VID||ow.id===RID||ow.id===PID||ow.id==='__ax_pre_dark'))continue;
    if(sh.cssRules)walkRules(sh.cssRules);
   }catch(e){}
  }
 }
 function restoreSuppressedDarkCss(){
  try{
   var nodes=document.querySelectorAll('[data-ax-orig-media]');
   for(var n=0;n<nodes.length;n++){
    var nd=nodes[n];
    var orig=nd.getAttribute('data-ax-orig-media');
    nd.removeAttribute('data-ax-orig-media');
    if(orig!==null)nd.setAttribute('media',orig);
   }
  }catch(e){}
  if(suppressedRules.length){
   for(var i=0;i<suppressedRules.length;i++){
    var r=suppressedRules[i];
    try{
     var origM=suppressedMedia?suppressedMedia.get(r):null;
     if(origM){r.media.mediaText=origM;if(suppressedMedia)suppressedMedia.delete(r);}
    }catch(e){}
   }
   suppressedRules=[];
  }
 }
 function promoteDarkCss(){
  if(!st.on||st.mode==='off')return;
  restoreSuppressedDarkCss();
  var out=[],sheets=document.styleSheets;
  if(!sheets||!sheets.length)return;
  for(var i=0;i<sheets.length;i++){
   var sh=sheets[i];
   try{
    if(!sh||sh.disabled)continue;
    var ow=sh.ownerNode;
    if(ow&&(ow.id===SID||ow.id===VID||ow.id===RID||ow.id===PID||ow.id==='__ax_pre_dark'))continue;
    if(promoSheets&&promoSheets.has(sh))continue;
    var rules=sh.cssRules;if(!rules)continue;
    for(var j=0;j<rules.length;j++){
     var r=rules[j];
     if(r.type===4&&r.conditionText&&/prefers-color-scheme\s*:\s*dark/i.test(r.conditionText)){
      var inner=r.cssRules;
      for(var k=0;k<inner.length;k++)out.push(inner[k].cssText);
     }
    }
    if(promoSheets)promoSheets.add(sh);
   }catch(e){}
  }
  if(out.length){
   var el=document.getElementById(PID);
   var next=(el?el.textContent:'')+'\n'+out.join('\n');
   setStyleEl(PID,next);
  }
 }
 function rewriteStyleSheets(){
  if(!st.on||(st.nativeDark&&!st.nativeFallback)||st.autoNative||st.mode!=='smart')return;
  var pal=getPalette();
  var bgS=toRgbStr(pal.bg[0],pal.bg[1],pal.bg[2],1);
  var sfS=toRgbStr(pal.sf[0],pal.sf[1],pal.sf[2],1);
  var cdS=toRgbStr(pal.cd[0],pal.cd[1],pal.cd[2],1);
  var bdS=toRgbStr(pal.bd[0],pal.bd[1],pal.bd[2],1);
  var fgS=toRgbStr(pal.fg[0],pal.fg[1],pal.fg[2],1);
  var muS=toRgbStr(pal.mu[0],pal.mu[1],pal.mu[2],1);
  var vars=[],seen={},ruleOut=[],ruleCount=0;
  var sheets=document.styleSheets;
  if(!sheets||!sheets.length)return;
  var bgRe=/(bg|background|surface|canvas|header|nav|bar|card|panel|modal|menu|sheet|dialog|popup|input|field|fill|base|page|body|container|section|box|tile|paper|white|light|elevated|chip|pill)/i;
  var fgRe=/(text|fg|foreground|ink|font|heading|title|label|copy|content|body-color|on-surface|on-background|primary-text|secondary-text|muted|subtle|caption|placeholder|icon)/i;
  var lkRe=/(link|anchor|url|accent|brand|action|primary(?!-bg))/i;
  var bdRe=/(border|divider|line|outline|stroke|separator|hairline|ring)/i;
  var skipSelRe=/(video|canvas|iframe|ytp-|player-control|__axSb|sb-ax-|progress-bar)/i;
  function mapRuleBg(c){
   var hsl=rgbToHsl(c.r,c.g,c.b);
   if(hsl[1]>=0.55&&c.lum<0.62)return null;
   if(hsl[1]<0.20)return c.lum>0.93?bgS:(c.lum>0.80?sfS:cdS);
   var tRgb=gradeRgb(hslToRgb(hsl[0],clamp(hsl[1]*0.42,0.10,0.34),clamp(0.11+(1-hsl[2])*0.18,0.09,0.22)),st.br,st.ct,st.sp,st.gs,true);
   return toRgbStr(tRgb[0],tRgb[1],tRgb[2],c.a);
  }
  function mapRuleFg(c){
   var hsl=rgbToHsl(c.r,c.g,c.b);
   if(hsl[1]<0.20)return c.lum<0.28?fgS:muS;
   var fRgb=gradeRgb(hslToRgb(hsl[0],clamp(hsl[1]*0.95,0.48,0.92),0.75),st.br,st.ct,st.sp*0.25,st.gs,false);
   return toRgbStr(fRgb[0],fRgb[1],fRgb[2],c.a);
  }
  function processRuleList(rules,depth){
   if(!rules||depth>3)return;
   var lim=Math.min(rules.length,1600);
   for(var j=0;j<lim;j++){
    var r=rules[j];
    if(!r)continue;
    if(r.type===4){
     var mt=(r.conditionText||(r.media&&r.media.mediaText)||'');
     if(/prefers-color-scheme\s*:\s*dark|\bprint\b/i.test(mt))continue;
     if(r.cssRules&&r.cssRules.length)processRuleList(r.cssRules,depth+1);
     continue;
    }
    if(r.type!==1){
     if(r.cssRules&&r.cssRules.length)processRuleList(r.cssRules,depth+1);
     continue;
    }
    if(!r.selectorText)continue;
    var sel=r.selectorText.trim();
    var stObj=r.style;if(!stObj)continue;
    if(/^(?::root|html|body|\[data-theme|\[data-color-scheme|\.light\b)/i.test(sel)){
     for(var k=0;k<stObj.length;k++){
      var prop=stObj[k];
      if(!prop||prop.indexOf('--')!==0||seen[prop])continue;
      var val=stObj.getPropertyValue(prop);
      var c=parseAnyColor(val);
      if(!c||c.a<0.50)continue;
      var hsl=rgbToHsl(c.r,c.g,c.b);
      if(bgRe.test(prop)&&c.lum>0.66){
       if(hsl[1]<0.25||(c.lum>0.84&&hsl[1]<0.55)){
        seen[prop]=1;
        var mv=mapRuleBg(c);
        if(mv)vars.push(prop+':'+mv+'!important;');
       }
      }else if(fgRe.test(prop)&&c.lum<0.44){
       seen[prop]=1;
       vars.push(prop+':'+mapRuleFg(c)+'!important;');
      }else if(lkRe.test(prop)&&c.lum<0.46&&hsl[1]>=0.30){
       seen[prop]=1;
       var lRgb=gradeRgb(hslToRgb(hsl[0],clamp(hsl[1]*0.95,0.52,0.95),0.74),st.br,st.ct,st.sp*0.25,st.gs,false);
       vars.push(prop+':'+toRgbStr(lRgb[0],lRgb[1],lRgb[2],c.a)+'!important;');
      }else if(bdRe.test(prop)&&c.lum>0.58&&hsl[1]<0.25){
       seen[prop]=1;
       vars.push(prop+':'+bdS+'!important;');
      }
     }
    }
    if(ruleCount<900&&!skipSelRe.test(sel)&&sel.indexOf('::')===-1){
     var decls=[];
     var keptBrightBg=false;
     var rawBg=stObj.getPropertyValue('background-color');
     if(rawBg){
      var bc=parseAnyColor(rawBg);
      if(bc&&bc.a>=0.45){
       if(bc.lum>0.56){
        var mbg=mapRuleBg(bc);
        if(mbg)decls.push('background-color:'+mbg+'!important;');
        else keptBrightBg=true;
       }else if(bc.lum>0.45){
        keptBrightBg=true;
       }
      }
     }
     var rawFg=stObj.getPropertyValue('color');
     if(rawFg&&!keptBrightBg){
      var fc=parseAnyColor(rawFg);
      if(fc&&fc.a>=0.45&&fc.lum<0.44){
       decls.push('color:'+mapRuleFg(fc)+'!important;');
      }
     }
     var rawBd=stObj.getPropertyValue('border-color');
     if(rawBd){
      var bdc=parseAnyColor(rawBd);
      if(bdc&&bdc.a>=0.45&&bdc.lum>0.58){
       var bdh=rgbToHsl(bdc.r,bdc.g,bdc.b);
       if(bdh[1]<0.24)decls.push('border-color:'+bdS+'!important;');
      }
     }
     if(decls.length){ruleOut.push(sel+'{'+decls.join('')+'}');ruleCount++;}
    }
   }
  }
  for(var i=0;i<sheets.length;i++){
   var sh=sheets[i];
   try{
    if(!sh||sh.disabled)continue;
    var ow=sh.ownerNode;
    if(ow&&(ow.id===SID||ow.id===VID||ow.id===RID||ow.id===PID||ow.id==='__ax_pre_dark'))continue;
    if(sh.cssRules)processRuleList(sh.cssRules,0);
   }catch(e){}
  }
  if(vars.length)setStyleEl(VID,':root{'+vars.join('')+'}');
  if(ruleOut.length)setStyleEl(RID,ruleOut.join('\n'));
 }
 function restoreElements(){
  if(rafId){cancelAnimationFrame(rafId);rafId=0;}
  if(mo){try{mo.disconnect();}catch(e){}mo=null;}
  if(headMo){try{headMo.disconnect();}catch(e){}headMo=null;headObservingHead=false;}
  if(moNativeTimer){clearTimeout(moNativeTimer);moNativeTimer=0;}
  if(moDeferTimer){clearTimeout(moDeferTimer);moDeferTimer=0;}
  if(lateRemapTimer){clearTimeout(lateRemapTimer);lateRemapTimer=0;}
  if(scrollTimer){clearTimeout(scrollTimer);scrollTimer=0;}
  moQueued=false;moPending=[];pendingQueue=[];
  setStyleEl(VID,'');setStyleEl(RID,'');setStyleEl(PID,'');
  if(!touched.length)return;
  isApplying=true;
  try{
   for(var i=0;i<touched.length;i++){
    var el=touched[i];
    try{
     el.removeAttribute(ATTR);
     el.removeAttribute('data-ax-ps-b');
     el.removeAttribute('data-ax-ps-a');
     var saved=origMap?origMap.get(el):null;
     if(saved){
      if(saved.bg!==undefined)el.style.setProperty('background-color',saved.bg,saved.bgP||'');else el.style.removeProperty('background-color');
      if(saved.bgi!==undefined)el.style.setProperty('background-image',saved.bgi,saved.bgiP||'');else el.style.removeProperty('background-image');
      if(saved.fg!==undefined)el.style.setProperty('color',saved.fg,saved.fgP||'');else el.style.removeProperty('color');
      if(saved.bc!==undefined)el.style.setProperty('border-color',saved.bc,saved.bcP||'');else el.style.removeProperty('border-color');
      if(saved.btc!==undefined)el.style.setProperty('border-top-color',saved.btc,saved.btcP||'');else el.style.removeProperty('border-top-color');
      if(saved.bbc!==undefined)el.style.setProperty('border-bottom-color',saved.bbc,saved.bbcP||'');else el.style.removeProperty('border-bottom-color');
      if(saved.blc!==undefined)el.style.setProperty('border-left-color',saved.blc,saved.blcP||'');else el.style.removeProperty('border-left-color');
      if(saved.brc!==undefined)el.style.setProperty('border-right-color',saved.brc,saved.brcP||'');else el.style.removeProperty('border-right-color');
      if(saved.bs!==undefined)el.style.setProperty('box-shadow',saved.bs,saved.bsP||'');else el.style.removeProperty('box-shadow');
      if(saved.fl!==undefined)el.style.setProperty('fill',saved.fl,saved.flP||'');else el.style.removeProperty('fill');
      if(saved.sk!==undefined)el.style.setProperty('stroke',saved.sk,saved.skP||'');else el.style.removeProperty('stroke');
      if(saved.flt!==undefined)el.style.setProperty('filter',saved.flt,saved.fltP||'');else el.style.removeProperty('filter');
     }
    }catch(e){}
   }
  }finally{isApplying=false;}
  touched=[];
 }
 function saveOrig(el){
  if(!origMap||origMap.has(el))return;
  var s=el.style;
  origMap.set(el,{bg:s.getPropertyValue('background-color')||undefined,bgP:s.getPropertyPriority('background-color'),bgi:s.getPropertyValue('background-image')||undefined,bgiP:s.getPropertyPriority('background-image'),fg:s.getPropertyValue('color')||undefined,fgP:s.getPropertyPriority('color'),bc:s.getPropertyValue('border-color')||undefined,bcP:s.getPropertyPriority('border-color'),btc:s.getPropertyValue('border-top-color')||undefined,btcP:s.getPropertyPriority('border-top-color'),bbc:s.getPropertyValue('border-bottom-color')||undefined,bbcP:s.getPropertyPriority('border-bottom-color'),blc:s.getPropertyValue('border-left-color')||undefined,blcP:s.getPropertyPriority('border-left-color'),brc:s.getPropertyValue('border-right-color')||undefined,brcP:s.getPropertyPriority('border-right-color'),bs:s.getPropertyValue('box-shadow')||undefined,bsP:s.getPropertyPriority('box-shadow'),fl:s.getPropertyValue('fill')||undefined,flP:s.getPropertyPriority('fill'),sk:s.getPropertyValue('stroke')||undefined,skP:s.getPropertyPriority('stroke'),flt:s.getPropertyValue('filter')||undefined,fltP:s.getPropertyPriority('filter')});
  el.setAttribute(ATTR,'1');touched.push(el);
 }
 function isGoogleSearchHost(){
  var h=(location.hostname||'').toLowerCase().replace(/^www\./,'');
  return /^google\.(com|co\.[a-z]{2}|com\.[a-z]{2}|[a-z]{2,3})$/.test(h);
 }
 function googleSearchDarkTokens(bg,sf,cd,bd,fg,mu,lk,vl){
  if(!isGoogleSearchHost())return '';
  return ':root,body{--COEmY:'+fg+'!important;--YLNNHc:'+fg+'!important;--bbQxAb:'+mu+'!important;--IXoxU:'+mu+'!important;--JKqx2:'+lk+'!important;--gS5jXb:'+bd+'!important;--XHdtze:'+bg+'!important;--m3c1:'+lk+'!important;--m3c2:'+sf+'!important;--m3c3:'+fg+'!important;--m3c5:'+cd+'!important;--m3c6:'+cd+'!important;--m3c7:'+sf+'!important;--m3c9:'+fg+'!important;--m3c10:'+mu+'!important;--m3c11:'+fg+'!important;--m3c12:'+lk+'!important;--m3c13:'+cd+'!important;--m3c15:'+lk+'!important;--m3c16:'+sf+'!important;--m3c17:'+bd+'!important;--m3c18:'+sf+'!important;--m3c19:'+cd+'!important;--m3c20:'+sf+'!important;--m3c21:'+fg+'!important;--m3c22:'+cd+'!important;--m3c23:'+fg+'!important;}'
   +'a:link h3,a:link [role="heading"],.LC20lb,.DKV0Md,.MBeuO{color:'+lk+'!important;}'
   +'a:visited h3,a:visited .LC20lb{color:'+vl+'!important;}'
   +'[data-q],[data-sgrd],[jsname="yEVEwb"],.related-question-pair,.wQiwMc,.s75CSd,.CSkcDe,.BNeawe,.VwiC3b{color:'+fg+'!important;}'
   +'.MUxGbd,.yXK7lf,.VwiC3b span{color:'+mu+'!important;}'
   +'.RNNXgb,.A8SBwf,.SDkEP{background-color:'+sf+'!important;border-color:'+bd+'!important;}'
   +'.k8XOCe,.Q71vJc,.T7sFge,.nPDzT{background-color:'+cd+'!important;color:'+fg+'!important;border-color:'+bd+'!important;}';
 }
 function buildSmartCss(){
  var pal=getPalette();
  var bg=toRgbStr(pal.bg[0],pal.bg[1],pal.bg[2],1);
  var sf=toRgbStr(pal.sf[0],pal.sf[1],pal.sf[2],1);
  var cd=toRgbStr(pal.cd[0],pal.cd[1],pal.cd[2],1);
  var bd=toRgbStr(pal.bd[0],pal.bd[1],pal.bd[2],1);
  var fg=toRgbStr(pal.fg[0],pal.fg[1],pal.fg[2],1);
  var mu=toRgbStr(pal.mu[0],pal.mu[1],pal.mu[2],1);
  var lk=toRgbStr.apply(null,gradeRgb(hexToRgb(st.lk),st.br,st.ct,st.sp*0.30,st.gs,false));
  var vl=toRgbStr.apply(null,gradeRgb(hexToRgb(st.vl),st.br,st.ct,st.sp*0.30,st.gs,false));
  var imgFltParts=[];
  if(st.img<0.99)imgFltParts.push('brightness('+st.img.toFixed(2)+') contrast(1.03)');
  if(st.preset==='sepia')imgFltParts.push('sepia(0.14)');
  var imgFlt=imgFltParts.length?('filter:'+imgFltParts.join(' ')+'!important;transition:filter .18s ease;'):'';
  return ':root{color-scheme:dark!important;--ax-bg:'+bg+';--ax-sf:'+sf+';--ax-cd:'+cd+';--ax-bd:'+bd+';--ax-fg:'+fg+';--ax-mu:'+mu+';--ax-lk:'+lk+';--ax-vl:'+vl+';--ax-sel:'+st.sel+';background-color:'+bg+'!important;color:'+fg+';}'
   +'body{background-color:'+bg+'!important;color:'+fg+';'+(st.tb?'-webkit-font-smoothing:antialiased;text-rendering:optimizeLegibility;':'')+'}'
   +'header:not(['+ATTR+']),nav:not(['+ATTR+']),footer:not(['+ATTR+']),[role="banner"]:not(['+ATTR+']),[role="navigation"]:not(['+ATTR+']),[role="contentinfo"]:not(['+ATTR+']),[role="tablist"]:not(['+ATTR+']){background-color:'+sf+'!important;border-color:'+bd+'!important;}'
   +'[role="dialog"]:not(['+ATTR+']),[role="menu"]:not(['+ATTR+']),[role="listbox"]:not(['+ATTR+']),dialog:not(['+ATTR+']){background-color:'+sf+'!important;color:'+fg+'!important;border-color:'+bd+'!important;}'
   +'h1:not(['+ATTR+']),h2:not(['+ATTR+']),h3:not(['+ATTR+']),h4:not(['+ATTR+']),h5:not(['+ATTR+']),h6:not(['+ATTR+']),p:not(['+ATTR+']),li:not(['+ATTR+']),dt:not(['+ATTR+']),dd:not(['+ATTR+']),label:not(['+ATTR+']),summary:not(['+ATTR+']),figcaption:not(['+ATTR+']),caption:not(['+ATTR+']){color:'+fg+';}'
   +(st.bt?'p,li,dd,blockquote,article,td{font-weight:500;text-shadow:0 0 0.01px currentColor;}':'')
   +'a:link:not(['+ATTR+']),a:link:not(['+ATTR+']) h1,a:link:not(['+ATTR+']) h2,a:link:not(['+ATTR+']) h3,a:link:not(['+ATTR+']) h4{color:'+lk+';}a:visited:not(['+ATTR+']),a:visited:not(['+ATTR+']) h3{color:'+vl+';}hr{border-color:'+bd+'!important;}'
   +'input:not(['+ATTR+']),textarea:not(['+ATTR+']),select:not(['+ATTR+']),option:not(['+ATTR+']){background-color:'+sf+';color:'+fg+';border-color:'+bd+';}'
   +'button:not(['+ATTR+']){border-color:'+bd+';}'
   +'input::placeholder,textarea::placeholder{color:'+mu+'!important;opacity:0.85!important;}'
   +'pre:not(['+ATTR+']),code:not(['+ATTR+']),kbd:not(['+ATTR+']),samp:not(['+ATTR+']),blockquote:not(['+ATTR+']),fieldset:not(['+ATTR+']),details:not(['+ATTR+']){background-color:'+sf+';color:'+fg+';border-color:'+bd+';}'
   +'mark:not(['+ATTR+']){background-color:#4A3B12!important;color:#FFF3C4!important;}'
   +'table,th,td{border-color:'+bd+';}th:not(['+ATTR+']){background-color:'+sf+';color:'+fg+';}::selection{background:'+st.sel+'!important;color:#ffffff!important;}'
   +'[data-ax-ps-b="g"]::before,[data-ax-ps-a="g"]::after{background-image:none!important;}'
   +'[data-ax-ps-b="s"]::before,[data-ax-ps-a="s"]::after{background-image:none!important;background-color:'+sf+'!important;}'
   +googleSearchDarkTokens(bg,sf,cd,bd,fg,mu,lk,vl)
   +(imgFlt?'img,picture,video,canvas{'+imgFlt+'}img:hover,video:hover,video:fullscreen,:-webkit-full-screen,:-webkit-full-screen video{filter:none!important;}':'')
   +'::-webkit-scrollbar{width:8px;height:8px;background:'+bg+';}::-webkit-scrollbar-thumb{background:'+bd+';border-radius:4px;}';
 }
 function buildNativeGuardCss(){
  var h=(location.hostname||'').toLowerCase();
  var bg=st.bg||'#181C22',sf=st.sf||'#222730',cd=st.cd||'#2B313D',bd=st.bd||'#3C4454',fg=st.fg||'#F0F3F8',mu=st.mu||'#AAB4C4';
  var css=':root{color-scheme:dark!important;}';
  if(h==='youtube.com'||h==='m.youtube.com'||h.endsWith('.youtube.com')){
   try{
    document.documentElement.setAttribute('dark','');
    if(!/(?:^|;\s*)PREF=[^;]*f6=400/.test(document.cookie)){
     var pm=document.cookie.match(/(?:^|;\s*)PREF=([^;]*)/);
     var pv=pm?pm[1].replace(/(?:^|&)f6=[^&]*/g,'').replace(/^&|&$/g,''):'';
     document.cookie='PREF='+(pv?pv+'&f6=400':'f6=400')+'; domain=.youtube.com; path=/; max-age=31536000; SameSite=Lax';
    }
   }catch(e){}
   css+='html,body,ytm-app,ytd-app{background-color:'+bg+'!important;color:'+fg+'!important;--yt-spec-base-background:'+bg+'!important;--yt-spec-general-background-a:'+bg+'!important;--yt-spec-general-background-b:'+sf+'!important;--yt-spec-general-background-c:'+cd+'!important;--yt-spec-brand-background-solid:'+bg+'!important;--yt-spec-brand-background-primary:'+bg+'!important;--yt-spec-brand-background-secondary:'+sf+'!important;--yt-spec-raised-background:'+sf+'!important;--yt-spec-menu-background:'+sf+'!important;--yt-spec-text-primary:'+fg+'!important;--yt-spec-text-secondary:'+mu+'!important;--yt-spec-icon-active-other:'+fg+'!important;--yt-spec-icon-inactive:'+mu+'!important;--yt-spec-10-percent-layer:'+bd+'!important;--yt-spec-outline:'+bd+'!important;--yt-spec-additive-background:rgba(255,255,255,0.08)!important;--yt-spec-badge-chip-background:rgba(255,255,255,0.08)!important;--yt-spec-inverted-background:'+fg+'!important;--yt-spec-call-to-action:#3ea6ff!important;}'
    +'ytm-watch,ytm-single-column-watch-next-results-renderer,ytm-item-section-renderer,ytm-section-list-renderer,ytm-browse,ytm-search,ytm-video-with-context-renderer,ytm-compact-video-renderer,ytm-rich-item-renderer,ytm-slim-video-metadata-section-renderer,.watch-below-the-player,.page-container{background-color:'+bg+'!important;color:'+fg+'!important;}'
    +'ytm-comments-entry-point-header-renderer,.comment-simplebox-renderer,ytm-slim-video-information-renderer,ytm-chip-cloud-chip-renderer[chip-style="STYLE_DEFAULT"]{background-color:'+sf+'!important;color:'+fg+'!important;border-color:'+bd+'!important;}'
    +'ytm-mobile-topbar-renderer,header.mobile-topbar-header,.mobile-topbar-header,ytm-header-bar,ytm-pivot-bar-renderer,ytm-pivot-bar-item-renderer,ytm-chip-cloud-renderer,.chip-bar{background-color:'+bg+'!important;color:'+fg+'!important;border-color:'+bd+'!important;}'
    +'.mobile-topbar-header .searchbox-input,ytm-searchbox input,.ytSearchboxComponentInputBox,ytm-searchbox,yt-searchbox{background-color:'+sf+'!important;color:'+fg+'!important;border-color:'+bd+'!important;}'
    +'.sbdd_a,.sbdd_b,.sbsb_a,.sbsb_b,.sbsb_c,.sbqs_c,.gstl_50,.ytSearchboxComponentSuggestionsContainer,.ytSuggestionComponentSuggestion,ytm-searchbox-suggestions,[role="listbox"],[role="option"]{background-color:'+sf+'!important;color:'+fg+'!important;border-color:'+bd+'!important;}'
    +'.sbsb_c:hover,.sbsb_d,.ytSuggestionComponentSuggestion:hover,[role="option"]:hover{background-color:'+bd+'!important;}'
    +'bottom-sheet-container,ytm-bottom-sheet-renderer,.bottom-sheet-renderer-wrapper,yt-sheet-view-model,yt-list-view-model,yt-list-item-view-model,tp-yt-paper-dialog,dialog,ytm-menu-service-item-renderer,ytm-menu-navigation-item-renderer,ytm-menu-item,ytm-toggle-menu-service-item-renderer{background-color:'+sf+'!important;color:'+fg+'!important;border-color:'+bd+'!important;}';
  }else if(st.preset==='oled'||st.preset==='sepia'){
   css+='html,body{background-color:'+bg+'!important;color:'+fg+'!important;}'
    +':root{--color-canvas-default:'+bg+'!important;--bgColor-default:'+bg+'!important;--bgColor-muted:'+sf+'!important;--color-canvas-subtle:'+sf+'!important;--XHdtze:'+bg+'!important;--m3c2:'+sf+'!important;--m3c5:'+cd+'!important;--m3c7:'+sf+'!important;--m3c16:'+sf+'!important;--m3c18:'+sf+'!important;--m3c20:'+sf+'!important;}';
  }
  var ngParts=[];
  if(st.img<0.99)ngParts.push('brightness('+st.img.toFixed(2)+')');
  if(st.preset==='sepia')ngParts.push('sepia(0.16)');
  if(ngParts.length){
   css+='img,picture{filter:'+ngParts.join(' ')+'!important;}video:fullscreen,:-webkit-full-screen,:-webkit-full-screen video{filter:none!important;}';
  }
  return css;
 }
 function buildFilterCss(){
  var inv=st.preset==='oled'?'1.00':(st.preset==='sepia'?'0.90':'0.895');
  var effSp=st.preset==='sepia'?Math.max(st.sp,0.28):(st.preset==='oled'&&st.sp<=0.05?0:st.sp);
  var f='invert('+inv+') hue-rotate(180deg) brightness('+st.br.toFixed(2)+') contrast('+st.ct.toFixed(2)+')'+(effSp>0.01?' sepia('+effSp.toFixed(2)+')':'')+(st.gs>0.01?' grayscale('+st.gs.toFixed(2)+')':'');
  var mf='invert(1) hue-rotate(180deg) brightness('+st.img.toFixed(2)+') contrast(1.03)'+(st.preset==='sepia'?' sepia(0.08)':'');
  var M='img,video,canvas,iframe,embed,object,svg image,[role="img"],[style*="background-image:url"],[style*="background-image: url"]';
  return ':root{color-scheme:dark!important;background-color:'+st.bg+'!important;filter:'+f+'!important;}'
   +'body{background-color:#ffffff;'+(st.tb?'-webkit-font-smoothing:antialiased;':'')+'}'
   +M+'{filter:'+mf+'!important;}'
   +'picture img,picture video,figure picture img,[style*="background-image"] img,[style*="background-image"] video,iframe img,svg svg,svg image{filter:none!important;}'
   +(st.ii?'img[src$=".svg"],img[src*=".svg?"]{filter:brightness(1.06)!important;}':'img[src$=".svg"],img[src*=".svg?"]{filter:none!important;}')
   +'video:fullscreen,:-webkit-full-screen,:-webkit-full-screen video{filter:none!important;}'
   +(st.bt?'p,li,article,td{font-weight:500;}':'')
   +'::-webkit-scrollbar{width:8px;height:8px;background:'+st.bg+';}::-webkit-scrollbar-thumb{background:'+st.bd+';border-radius:4px;}';
 }
 function hasLightGradient(bgi){
  if(!bgi||bgi==='none'||bgi.indexOf('gradient(')<0)return false;
  var ms=bgi.match(/rgba?\([^)]+\)|hsla?\([^)]+\)|color\([^)]+\)|ok(?:lch|lab)\([^)]+\)|#[0-9a-fA-F]{3,8}\b|\bwhite\b/gi);
  if(!ms)return false;
  for(var i=0;i<ms.length;i++){var c=parseAnyColor(ms[i]);if(c&&c.a>=0.30&&c.lum>0.55)return true;}
  return false;
 }
 function remapPseudo(el,which,attr){
  try{
   var ps=getComputedStyle(el,which);
   if(!ps||!ps.content||ps.content==='none'||ps.content==='normal')return;
   var pbg=parseCol(ps.backgroundColor);
   var pbgi=ps.backgroundImage||'';
   var lightSolid=pbg&&pbg.a>=0.42&&pbg.lum>0.46&&rgbToHsl(pbg.r,pbg.g,pbg.b)[1]<0.32;
   var lightGrad=hasLightGradient(pbgi);
   if(lightSolid){saveOrig(el);el.setAttribute(attr,'s');}
   else if(lightGrad){saveOrig(el);el.setAttribute(attr,'g');}
  }catch(e){}
 }
 function hasLightInsetShadow(bs){
  if(!bs||bs==='none'||bs.indexOf('inset')<0)return false;
  var ms=bs.match(/rgba?\([^)]+\)|#[0-9a-fA-F]{3,8}\b/gi);
  if(!ms)return false;
  for(var i=0;i<ms.length;i++){var c=parseAnyColor(ms[i]);if(c&&c.a>=0.55&&c.lum>0.72)return true;}
  return false;
 }
 function effectiveBg(el,pal){
  var cur=el?el.parentElement:null,steps=0;
  while(cur&&steps<8){
   try{
    var c=parseCol(getComputedStyle(cur).backgroundColor);
    if(c&&c.a>=0.35)return c;
   }catch(e){}
   if(cur.parentElement){cur=cur.parentElement;}
   else if(cur.getRootNode){var rn=cur.getRootNode();cur=(rn&&rn.host)?rn.host:null;}
   else{cur=null;}
   steps++;
  }
  return {r:pal.bg[0],g:pal.bg[1],b:pal.bg[2],a:1,lum:(0.2126*pal.bg[0]+0.7152*pal.bg[1]+0.0722*pal.bg[2])/255};
 }
 var SKIP_TAGS={SCRIPT:1,STYLE:1,LINK:1,META:1,NOSCRIPT:1,IMG:1,VIDEO:1,AUDIO:1,CANVAS:1,IFRAME:1,PICTURE:1,SOURCE:1,OBJECT:1,EMBED:1,BR:1,WBR:1,HTML:1,BODY:1};
 function isInsideMediaPlayer(el){
  try{
   if(!el||!el.closest)return false;
   return !!el.closest('#player-container-id,#player-control-container,#movie_player,#shorts-player,#player-control-overlay,.html5-video-player,.html5-video-container,.player-controls-background-container,.player-controls-background,.player-controls-content,.player-controls-top,.player-controls-middle,.player-controls-bottom,.player-controls-pb,ytm-player,ytm-custom-control,.ytp-chrome-top,.ytp-chrome-bottom,.ytp-chrome-controls,.vjs-control-bar,.jw-controls,.plyr__controls');
  }catch(e){return false;}
 }
 function blendOnBg(fgRgb,alpha,bgObj){
  var a=clamp(alpha,0,1);
  return [Math.round(fgRgb[0]*a+bgObj.r*(1-a)),Math.round(fgRgb[1]*a+bgObj.g*(1-a)),Math.round(fgRgb[2]*a+bgObj.b*(1-a))];
 }
 function isColorfulSvg(svg){
  try{
   var shapes=svg.querySelectorAll('path,circle,rect,polygon,ellipse,line,polyline');
   var lim=Math.min(shapes.length,16);
   for(var i=0;i<lim;i++){
    var sh=shapes[i];
    var fa=sh.getAttribute('fill')||'',sa=sh.getAttribute('stroke')||'';
    if(fa.indexOf('url(')>=0||sa.indexOf('url(')>=0)return true;
    var scs=getComputedStyle(sh);
    var c1=parseCol(scs.fill),c2=parseCol(scs.stroke);
    if(c1&&c1.a>=0.4){var h1=rgbToHsl(c1.r,c1.g,c1.b);if(h1[1]>0.24&&c1.lum>0.12&&c1.lum<0.92)return true;}
    if(c2&&c2.a>=0.4){var h2=rgbToHsl(c2.r,c2.g,c2.b);if(h2[1]>0.24&&c2.lum>0.12&&c2.lum<0.92)return true;}
   }
  }catch(e){}
  return false;
 }
 var ELEVATED_TAGS={BUTTON:1,INPUT:1,SELECT:1,TEXTAREA:1,ARTICLE:1,ASIDE:1,DIALOG:1};
 function remapNode(el,pal,skipDone){
  if(!el||el.nodeType!==1||SKIP_TAGS[el.tagName]||el.id===TID||isInsideMediaPlayer(el))return;
  var cs=getComputedStyle(el);if(!cs||cs.display==='none'||cs.visibility==='hidden')return;
  var bgi0=cs.backgroundImage||'';
  if(skipDone&&el.hasAttribute(ATTR)){
   var curBg=parseCol(cs.backgroundColor);
   var curFg=parseCol(cs.color);
   var bgOk=!curBg||curBg.lum<=0.48;
   var fgOk=!curFg||(curFg.lum>=0.46&&curFg.a>=0.75);
   var gradOk=!hasLightGradient(bgi0);
   if(bgOk&&fgOk&&gradOk)return;
  }
  if(el.tagName==='SVG'||el.tagName==='svg'){
   if(!st.ii)return;
   var r=el.getBoundingClientRect();if(r.width>56||r.height>56||r.width<6||r.height<6)return;
   if(isColorfulSvg(el))return;
   var fc=parseCol(cs.fill),sc=parseCol(cs.stroke),cc=parseCol(cs.color);
   if((fc&&fc.lum<0.30)||(sc&&sc.lum<0.30)||(!fc&&!sc&&cc&&cc.lum<0.30)){
    var abg=effectiveBg(el,pal);
    if(abg.lum<0.45){
     saveOrig(el);
     el.style.setProperty('filter',st.preset==='sepia'?'brightness(0) invert(0.90) sepia(0.24)':'brightness(0) invert(0.92)','important');
    }
   }
   return;
  }
  remapPseudo(el,'::before','data-ax-ps-b');
  remapPseudo(el,'::after','data-ax-ps-a');
  var bgi=bgi0;
  var hasBgImg=bgi&&bgi!=='none'&&bgi.indexOf('url(')>=0;
  var isPatternBg=hasBgImg&&(bgi.indexOf('data:image/svg')>=0||cs.backgroundRepeat==='repeat');
  var bg=parseCol(cs.backgroundColor),didBgDark=false,mappedBgObj=null;
  var fg=parseCol(cs.color);
  var txtLen=el.textContent?el.textContent.trim().length:0;
  var isCoverPhoto=hasBgImg&&!isPatternBg&&cs.backgroundSize==='cover'&&txtLen<12;
  if(hasBgImg&&(txtLen>=8||isPatternBg)&&bgi.indexOf('rgba(12,15,20,0.')<0){
   var brc=el.getBoundingClientRect();
   if(brc.width>=120&&brc.height>=48){
    saveOrig(el);
    var veilA=isPatternBg?'0.78':'0.64';
    el.style.setProperty('background-image','linear-gradient(rgba(12,15,20,'+veilA+'),rgba(12,15,20,'+veilA+')),'+bgi,'important');
    didBgDark=true;
    mappedBgObj={r:pal.sf[0],g:pal.sf[1],b:pal.sf[2],a:1,lum:(0.2126*pal.sf[0]+0.7152*pal.sf[1]+0.0722*pal.sf[2])/255};
   }
  }
  if(hasLightGradient(bgi)&&!didBgDark){
   saveOrig(el);
   el.style.setProperty('background-image','none','important');
   var grc=el.getBoundingClientRect();
   var isEdgeFade=(grc.width<96||grc.height<44)&&txtLen===0;
   if(!isEdgeFade&&(!bg||bg.lum>0.42)){
    el.style.setProperty('background-color',toRgbStr(pal.sf[0],pal.sf[1],pal.sf[2],1),'important');
    didBgDark=true;
    mappedBgObj={r:pal.sf[0],g:pal.sf[1],b:pal.sf[2],a:1,lum:(0.2126*pal.sf[0]+0.7152*pal.sf[1]+0.0722*pal.sf[2])/255};
   }
  }
  if(hasLightInsetShadow(cs.boxShadow)){
   saveOrig(el);
   el.style.setProperty('box-shadow','none','important');
  }
  if(bg&&!isCoverPhoto&&bg.lum>0.42){
   var hsl=rgbToHsl(bg.r,bg.g,bg.b);
   var isVibrantCta=hsl[1]>=0.55&&bg.lum<0.62&&fg&&fg.lum>0.80;
   if(!isVibrantCta){
    saveOrig(el);
    var mapped;
    if(hsl[1]<0.18){
     var brPx=parseFloat(cs.borderTopLeftRadius)||0;
     var hasElev=ELEVATED_TAGS[el.tagName]||el.getAttribute('role')==='button'||brPx>=6||(cs.boxShadow&&cs.boxShadow!=='none')||(cs.borderTopWidth&&cs.borderTopWidth!=='0px');
     if(bg.lum>0.92){
      if(hasElev){
       var pBg=effectiveBg(el,pal);
       mapped=(pBg.lum>0.09&&pBg.lum<0.22)?pal.cd:pal.sf;
      }else{mapped=pal.bg;}
     }else if(bg.lum>0.78){mapped=pal.sf;}
     else{mapped=pal.cd;}
    }else if(bg.lum>0.76&&hsl[1]<0.55){
     mapped=gradeRgb(hslToRgb(hsl[0],clamp(hsl[1]*0.42,0.10,0.34),clamp(0.11+(1-hsl[2])*0.18,0.09,0.22)),st.br,st.ct,st.sp,st.gs,true);
    }else{
     mapped=gradeRgb(hslToRgb(hsl[0],clamp(hsl[1]*0.58,0.16,0.52),clamp(0.14+(1-hsl[2])*0.18,0.12,0.26)),st.br,st.ct,st.sp,st.gs,true);
    }
    el.style.setProperty('background-color',toRgbStr(mapped[0],mapped[1],mapped[2],bg.a),'important');
    didBgDark=true;
    mappedBgObj={r:mapped[0],g:mapped[1],b:mapped[2],a:bg.a,lum:(0.2126*mapped[0]+0.7152*mapped[1]+0.0722*mapped[2])/255};
   }
  }
  if(txtLen>=8&&el.children&&el.children.length>=2){
   try{
    var imgs=el.querySelectorAll(':scope > img, :scope > picture > img');
    if(imgs&&imgs.length){
     var crc=el.getBoundingClientRect();
     if(crc.width>=160&&crc.height>=80){
      for(var im=0;im<imgs.length;im++){
       var imgEl=imgs[im];
       if(imgEl.hasAttribute(ATTR))continue;
       var ics=getComputedStyle(imgEl);
       if(ics&&(ics.position==='absolute'||ics.position==='fixed')){
        var irc=imgEl.getBoundingClientRect();
        if(irc.width>=crc.width*0.6&&irc.height>=crc.height*0.6){
         saveOrig(imgEl);
         imgEl.style.setProperty('filter','brightness(0.42) contrast(1.06)','important');
        }
       }
      }
     }
    }
   }catch(e){}
  }
  var effBg=mappedBgObj||((bg&&bg.a>=0.45)?bg:effectiveBg(el,pal));
  if(fg){
   if(effBg.lum>0.55){
    if(fg.lum>0.58||contrastRatio(fg,effBg)<4.2){
     saveOrig(el);
     el.style.setProperty('color','rgb(24,27,32)','important');
    }
   }else if(!isCoverPhoto||didBgDark){
    var effFg=fg.a<0.98?blendOnBg([fg.r,fg.g,fg.b],fg.a,effBg):[fg.r,fg.g,fg.b];
    var cr=contrastRatio(effFg,effBg);
    var minCr=st.tb?5.6:5.0;
    if(fg.lum<0.64||fg.a<0.78||cr<minCr){
     saveOrig(el);
     var fhsl=rgbToHsl(fg.r,fg.g,fg.b),mappedFg;
     var isLink=el.tagName==='A'||(el.closest&&!!el.closest('a'));
     var hueDeg=fhsl[0]*360;
     if(fhsl[1]<0.18){
      mappedFg=fg.lum<0.38?pal.fg:mixRgb(pal.fg,pal.mu,clamp((fg.lum-0.38)/0.30,0,1));
     }else if(isLink&&hueDeg>=195&&hueDeg<=262&&fhsl[1]>=0.30){
      mappedFg=gradeRgb(hexToRgb(st.lk),st.br,st.ct,st.sp*0.25,st.gs,false);
     }else if(isLink&&hueDeg>262&&hueDeg<=315&&fhsl[1]>=0.26){
      mappedFg=gradeRgb(hexToRgb(st.vl),st.br,st.ct,st.sp*0.25,st.gs,false);
     }else{
      var targetL=st.tb?clamp(0.74+(0.44-fg.lum)*0.14,0.70,0.80):clamp(0.68+(0.44-fg.lum)*0.14,0.65,0.76);
      var targetS=clamp(fhsl[1]*0.96,0.48,0.95);
      mappedFg=gradeRgb(hslToRgb(fhsl[0],targetS,targetL),st.br,st.ct,st.sp*0.25,st.gs,false);
      if(contrastRatio(mappedFg,effBg)<minCr){
       mappedFg=gradeRgb(hslToRgb(fhsl[0],clamp(targetS*0.86,0.40,0.86),0.84),st.br,st.ct,st.sp*0.25,st.gs,false);
      }
     }
     var outA=fg.a<0.88?clamp(fg.a+0.36,0.88,1.0):fg.a;
     if(contrastRatio(blendOnBg(mappedFg,outA,effBg),effBg)<4.8){mappedFg=pal.fg;outA=1.0;}
     el.style.setProperty('color',toRgbStr(mappedFg[0],mappedFg[1],mappedFg[2],outA),'important');
    }
   }
  }
  var bSides=[['borderTopColor','borderTopWidth','border-top-color'],['borderBottomColor','borderBottomWidth','border-bottom-color'],['borderLeftColor','borderLeftWidth','border-left-color'],['borderRightColor','borderRightWidth','border-right-color']];
  for(var bs=0;bs<4;bs++){
   var bw=cs[bSides[bs][1]];
   if(!bw||bw==='0px')continue;
   var bc=parseCol(cs[bSides[bs][0]]);
   if(bc&&bc.lum>0.56){
    var bhsl=rgbToHsl(bc.r,bc.g,bc.b);
    if(bhsl[1]<0.22){
     saveOrig(el);
     el.style.setProperty(bSides[bs][2],toRgbStr(pal.bd[0],pal.bd[1],pal.bd[2],bc.a),'important');
    }
   }
  }
 }
 function collectNodes(roots,maxNodes){
  var out=[],cap=maxNodes||18000;
  function walk(root){
   if(!root||out.length>=cap)return;
   if(root.nodeType===1&&!SKIP_TAGS[root.tagName]&&root.id!==TID)out.push(root);
   var all=root.querySelectorAll?root.querySelectorAll('*'):[];
   for(var i=0;i<all.length&&out.length<cap;i++){
    var n=all[i];
    if(SKIP_TAGS[n.tagName]||n.id===TID)continue;
    out.push(n);
    if(n.shadowRoot&&out.length<cap)walk(n.shadowRoot);
   }
  }
  for(var r=0;r<roots.length&&out.length<cap;r++)walk(roots[r]);
  return out;
 }
 function darkenSubtree(root,pal){
  isApplying=true;
  try{
   var nodes=collectNodes([root],1200);
   for(var i=0;i<nodes.length;i++)remapNode(nodes[i],pal,false);
  }finally{isApplying=false;}
 }
 function viewportHitElements(){
  var out=[];
  if(!document.elementsFromPoint||innerWidth<60||innerHeight<120)return out;
  var seen=typeof Set==='function'?new Set():null;
  var xs=[0.14,0.50,0.86],ys=[0.08,0.28,0.50,0.72,0.90];
  for(var yi=0;yi<ys.length;yi++){
   var py=Math.round(innerHeight*ys[yi]);
   for(var xi=0;xi<xs.length;xi++){
    var els=document.elementsFromPoint(Math.round(innerWidth*xs[xi]),py);
    for(var k=0;k<els.length&&k<10;k++){
     var el=els[k];
     if(!el||el.nodeType!==1||SKIP_TAGS[el.tagName]||el.id===TID)continue;
     if(seen){if(!seen.has(el)){seen.add(el);out.push(el);}}else if(out.indexOf(el)<0)out.push(el);
    }
   }
  }
  return out;
 }
 function scanNativeBrightOverlays(roots){
  if(!st.on||st.mode==='off'||st.mode==='nativeOnly'||st.autoNative||!document.body)return;
  var pal=getPalette();
  var cands=[];
  if(roots&&roots.length){
   cands=collectNodes(roots,260);
  }else{
   var qs=document.querySelectorAll('[data-color-mode="light"],[data-theme="light"],dialog,[role="dialog"],[role="listbox"],[role="menu"],[class*="modal"],[class*="dialog"],[class*="sheet"],[class*="drawer"],[class*="suggest"],[class*="popover"],[class*="dropdown"]');
   var ql=Math.min(qs.length,180);
   for(var q=0;q<ql;q++)cands.push(qs[q]);
  }
  for(var i=0;i<cands.length;i++){
   var el=cands[i];
   if(!el||el.nodeType!==1||SKIP_TAGS[el.tagName]||el.id===TID||el.hasAttribute(ATTR)||isInsideMediaPlayer(el))continue;
   var tg=el.tagName;
   if(tg==='BUTTON'||tg==='A'||tg==='INPUT'||tg==='SELECT'||tg==='TEXTAREA'||tg==='LABEL')continue;
   var rl=el.getAttribute('role')||'';
   if(rl==='button'||rl==='tab'||rl==='switch'||rl==='link')continue;
   var cs=getComputedStyle(el);if(!cs||cs.display==='none'||cs.visibility==='hidden'||parseFloat(cs.opacity)<0.25)continue;
   var bg=parseCol(cs.backgroundColor);
   var bgi=cs.backgroundImage||'';
   var isLightGrad=hasLightGradient(bgi);
   if(!isLightGrad&&(!bg||bg.a<0.55||bg.lum<0.62))continue;
   var rc=el.getBoundingClientRect();
   var explicitLight=el.getAttribute('data-theme')==='light'||el.getAttribute('data-color-mode')==='light';
   if(explicitLight){if(rc.width<140||rc.height<64)continue;}
   else{if(rc.width<220||rc.height<100)continue;}
   if(bg){
    var hsl=rgbToHsl(bg.r,bg.g,bg.b);
    if(hsl[1]>=0.28)continue;
   }
   if(bgi&&bgi!=='none'&&bgi.indexOf('url(')>=0&&bgi.indexOf('data:image/svg')<0&&cs.backgroundSize==='cover')continue;
   darkenSubtree(el,pal);
  }
 }
 var pendingQueue=[];
 var lastScrollEventAt=0,lastNativeOverlayAt=0;
 function isActivelyScrolling(){return (performance.now()-lastScrollEventAt)<220;}
 function scheduleIdle(fn,timeoutMs){
  if(typeof window.requestIdleCallback==='function')window.requestIdleCallback(fn,{timeout:timeoutMs||400});
  else setTimeout(fn,48);
 }
 function scanViewportSmart(){
  if(!st.on||st.mode==='off'||st.mode==='nativeOnly'||!document.body||document.hidden||isActivelyScrolling())return;
  if((st.autoNative&&st.autoSkip)||(st.nativeDark&&!st.nativeFallback)){
   var nowO=performance.now();
   if((nowO-lastNativeOverlayAt)<900)return;
   lastNativeOverlayAt=nowO;
   scanNativeBrightOverlays();
   return;
  }
  if(st.mode!=='smart')return;
  var pal=getPalette();
  var vh=window.innerHeight||900;
  isApplying=true;
  try{
   var t0=performance.now();
   // O(viewport) hit-test first so scrolled sections on huge DOMs (e.g. GitHub) darken immediately.
   var hits=viewportHitElements();
   var seen=typeof Set==='function'?new Set():null;
   for(var hi=0;hi<hits.length&&(performance.now()-t0)<9.0;hi++){
    var hEl=hits[hi];
    if(seen)seen.add(hEl);
    remapNode(hEl,pal,true);
    if(hEl.children&&hEl.children.length&&hEl.children.length<=80){
     var kids=hEl.querySelectorAll('*');
     var klim=Math.min(kids.length,240);
     for(var ki=0;ki<klim&&(performance.now()-t0)<9.0;ki++){
      var kn=kids[ki];
      if(!kn||SKIP_TAGS[kn.tagName]||kn.id===TID)continue;
      if(seen&&seen.has(kn))continue;
      if(seen)seen.add(kn);
      var krc=kn.getBoundingClientRect();
      if(krc.bottom>=-160&&krc.top<=vh+320)remapNode(kn,pal,true);
     }
    }
   }
  }finally{isApplying=false;}
 }
 function hookScrollScan(){
  if(scrollHooked)return;scrollHooked=true;
  window.addEventListener('scroll',function(){
   lastScrollEventAt=performance.now();
   if(!st.on||st.mode==='off'||st.mode==='nativeOnly')return;
   if(scrollTimer)clearTimeout(scrollTimer);
   scrollTimer=setTimeout(function(){
    scrollTimer=0;
    if(!isActivelyScrolling())scheduleIdle(scanViewportSmart,450);
   },240);
  },{passive:true});
 }
 function runSmartRemap(roots,skipDone){
  if(!st.on||(st.nativeDark&&!st.nativeFallback)||st.autoNative||st.mode!=='smart'||!document.body)return;
  hookScrollScan();
  var pal=getPalette();
  var listRoots=roots&&roots.length?roots:[document.body];
  var list=collectNodes(listRoots,roots?3200:24000);
  var visible=[],rest=[],vh=window.innerHeight||900,tStart=performance.now();
  var scanBudget=roots?4.5:9.0;
  for(var k=0;k<list.length;k++){
   var el=list[k];
   if((performance.now()-tStart)<scanBudget){
    var rc=el.getBoundingClientRect();
    if(rc.top<vh+180&&rc.bottom>-180){visible.push(el);continue;}
   }
   rest.push(el);
  }
  isApplying=true;
  try{
   withPreDisabled(function(){
    var tRemap=performance.now();
    var remapBudget=roots?7.5:24.0;
    for(var v=0;v<visible.length;v++){
     if(v>0&&(v&7)===0&&(performance.now()-tRemap)>remapBudget){
      for(var rem=v;rem<visible.length;rem++)rest.unshift(visible[rem]);
      break;
     }
     remapNode(visible[v],pal,skipDone);
    }
   });
  }finally{isApplying=false;}
  if(!hasPendingSheets()){dropPreDark();}
  else if(!preDropTimer){preDropTimer=setTimeout(function(){preDropTimer=0;if(document.body&&st.on&&st.mode==='smart'&&!(st.nativeDark&&!st.nativeFallback)&&!st.autoNative){rewriteStyleSheets();runSmartRemap([document.body],true);}dropPreDark();},2200);}
  if(!roots){pendingQueue=rest;}
  else if(rest.length){
   if(pendingQueue.length<24000){for(var ri=0;ri<rest.length;ri++)pendingQueue.push(rest[ri]);}
  }
  function step(){
   rafId=0;
   if(!st.on||(st.nativeDark&&!st.nativeFallback)||st.autoNative||st.mode!=='smart'){pendingQueue=[];return;}
   if(isActivelyScrolling()){
    if(pendingQueue.length&&!scrollTimer){
     scrollTimer=setTimeout(function(){scrollTimer=0;if(!rafId&&pendingQueue.length)rafId=requestAnimationFrame(step);},220);
    }
    return;
   }
   isApplying=true;
   try{
    var t0=performance.now();
    var batchPal=getPalette();
    while(pendingQueue.length&&(performance.now()-t0)<6.0){
     var nextEl=pendingQueue.shift();
     remapNode(nextEl,batchPal,true);
    }
   }finally{isApplying=false;}
   if(pendingQueue.length)rafId=requestAnimationFrame(step);
   else if(!hasPendingSheets())dropPreDark();
  }
  if(!rafId&&pendingQueue.length)rafId=requestAnimationFrame(step);
  if(!roots&&!lateRemapTimer){lateRemapTimer=setTimeout(function(){lateRemapTimer=0;if(st.on&&!(st.nativeDark&&!st.nativeFallback)&&!st.autoNative&&st.mode==='smart'&&document.body&&!isActivelyScrolling()){promoteDarkCss();rewriteStyleSheets();runSmartRemap([document.body],true);}},380);}
 }
 var spaHooked=false;
 function hookSpaNav(){
  if(spaHooked)return;spaHooked=true;
  function onRoute(){
   if(!st.on||st.mode==='off'||st.mode==='nativeOnly')return;
   setTimeout(function(){
    syncWikiTheme();
    if(st.autoSkip)detectAlreadyDarkOnce(true);
    if(st.nativeDark&&!st.nativeFallback){scanNativeBrightOverlays();}
    else if(!st.autoNative&&st.mode==='smart'&&document.body){promoteDarkCss();rewriteStyleSheets();runSmartRemap();}
   },180);
  }
  try{
   var ps=history.pushState,rs=history.replaceState;
   if(ps)history.pushState=function(){var r=ps.apply(this,arguments);onRoute();return r;};
   if(rs)history.replaceState=function(){var r=rs.apply(this,arguments);onRoute();return r;};
   window.addEventListener('popstate',onRoute);
  }catch(e){}
 }
 var moDeferTimer=0;
 var bootAt=(typeof performance!=='undefined'&&performance.now)?performance.now():Date.now();
 var visHooked=false;
 var headMo=null;
 var headObservingHead=false;
 var headStyleQueued=false;
 function scheduleMicro(fn){
  if(typeof queueMicrotask==='function')queueMicrotask(fn);
  else if(typeof Promise==='function')Promise.resolve().then(fn);
  else requestAnimationFrame(fn);
 }
 function scheduleFlushMutations(){
  if(moQueued||document.hidden)return;
  if(isActivelyScrolling()){
   if(!moDeferTimer){
    moDeferTimer=setTimeout(function(){moDeferTimer=0;if(moPending.length)scheduleFlushMutations();},220);
   }
   return;
  }
  var nowTs=(typeof performance!=='undefined'&&performance.now)?performance.now():Date.now();
  if((nowTs-bootAt)>=2500){
   if(!moDeferTimer){
    moDeferTimer=setTimeout(function(){moDeferTimer=0;if(moPending.length&&!document.hidden)flushMutations();},120);
   }
   return;
  }
  moQueued=true;
  // Flush in a microtask before Chromium paints the frame so SPA hydration never flashes white.
  scheduleMicro(function(){
   if(document.hidden){moQueued=false;return;}
   if(isActivelyScrolling()){
    moQueued=false;
    if(!moDeferTimer){
     moDeferTimer=setTimeout(function(){moDeferTimer=0;if(moPending.length)scheduleFlushMutations();},220);
    }
    return;
   }
   flushMutations();
  });
 }
 function flushMutations(){
  moQueued=false;
  var batch=moPending;moPending=[];
  if(!batch.length||document.hidden||!st.on||st.mode==='off'||st.mode==='nativeOnly')return;
  if(st.autoNative)return;
  if(st.nativeDark&&!st.nativeFallback){
   scanNativeBrightOverlays(batch);
   return;
  }
  if(st.mode==='smart')runSmartRemap(batch,false);
 }
 function hookFocusOverlayScan(){
  if(focusHooked)return;focusHooked=true;
  document.addEventListener('focusin',function(){
   if(!st.on||st.mode==='off'||st.mode==='nativeOnly'||st.autoNative)return;
   if(st.nativeDark&&!st.nativeFallback){
    scheduleIdle(function(){scanNativeBrightOverlays();},250);
   }
  },true);
 }
 function startHeadObserver(){
  if(!window.MutationObserver||!document.documentElement)return;
  if(!headMo){
   headMo=new MutationObserver(function(muts){
    if(isApplying)return;
    var needSheetRefresh=false;
    var bodyJustAdded=false;
    var headJustAdded=false;
    for(var i=0;i<muts.length;i++){
     var added=muts[i].addedNodes;
     for(var j=0;j<added.length;j++){
      var n=added[j];
      if(!n||n.nodeType!==1)continue;
      if(n.id===SID||n.id===VID||n.id===RID||n.id===PID||n.id===TID||n.id==='__ax_pre_dark')continue;
      var tag=n.tagName;
      if(tag==='BODY'){bodyJustAdded=true;}
      else if(tag==='HEAD'){headJustAdded=true;needSheetRefresh=true;}
      else if(tag==='STYLE'||(tag==='LINK'&&(n.getAttribute('rel')||'').toLowerCase()==='stylesheet')){
       needSheetRefresh=true;
      }
     }
    }
    if(headJustAdded&&document.head&&!headObservingHead){
     headObservingHead=true;
     headMo.observe(document.head,{childList:true,subtree:false});
    }
    if(bodyJustAdded&&st.on&&st.mode!=='off'&&st.mode!=='nativeOnly'){
     startObserver();
     if(st.mode==='smart'&&!(st.nativeDark&&!st.nativeFallback)&&!st.autoNative&&!isActivelyScrolling()){
      runSmartRemap([document.body],true);
     }
    }
    var themeAttrChanged=false;
    for(var ai=0;ai<muts.length;ai++){
     if(muts[ai].type==='attributes'){themeAttrChanged=true;break;}
    }
    if(themeAttrChanged&&st.on&&st.mode==='smart'&&st.autoSkip&&!(st.nativeDark&&!st.nativeFallback)){
     scheduleThemeRecheck();
    }
    if(needSheetRefresh&&!headStyleQueued){
     headStyleQueued=true;
     scheduleMicro(function(){
      headStyleQueued=false;
      if(st.light||st.mode==='off'){suppressDarkCss();watchPendingSheets();return;}
      if(!st.on||st.mode==='nativeOnly')return;
      promoteDarkCss();
      watchPendingSheets();
      if(st.autoSkip&&!(st.nativeDark&&!st.nativeFallback))detectAlreadyDarkOnce(true);
      if(st.mode==='smart'&&!(st.nativeDark&&!st.nativeFallback)&&!st.autoNative){
       rewriteStyleSheets();
       if(document.body&&!isActivelyScrolling())runSmartRemap([document.body],true);
      }
     });
    }
   });
   headMo.observe(document.documentElement,{childList:true,subtree:false,attributes:true,attributeFilter:['class','data-theme','data-color-mode','data-bs-theme','data-mode','data-mantine-color-scheme']});
  }
  if(document.head&&!headObservingHead){
   headObservingHead=true;
   headMo.observe(document.head,{childList:true,subtree:false});
  }
 }
 function startObserver(){
  hookSpaNav();
  hookFocusOverlayScan();
  hookScrollScan();
  startHeadObserver();
  if(!visHooked){
   visHooked=true;
   document.addEventListener('visibilitychange',function(){if(!document.hidden&&moPending.length)scheduleFlushMutations();});
  }
  if(mo||!window.MutationObserver||!document.body)return;
  mo=new MutationObserver(function(muts){
   if(isApplying||document.hidden||!st.on||st.mode==='off'||st.mode==='nativeOnly')return;
   var isNative=(st.nativeDark&&!st.nativeFallback)||st.autoNative;
   if(!isNative&&st.mode!=='smart')return;
   var seen=typeof Set==='function'?new Set(moPending):null;
   for(var i=0;i<muts.length&&moPending.length<160;i++){
    var m=muts[i];
    if(m.type==='attributes'){
     if(isNative)continue;
     var mt=m.target;
     if(m.attributeName==='style'&&isInsideMediaPlayer(mt))continue;
     if(mt&&mt.nodeType===1&&mt.id!==SID&&mt.id!==TID&&mt.id!==VID&&mt.id!==RID&&mt.id!==PID&&!SKIP_TAGS[mt.tagName]){
      if(seen){if(!seen.has(mt)){seen.add(mt);moPending.push(mt);}}
      else if(moPending.indexOf(mt)<0)moPending.push(mt);
     }
     continue;
    }
    var added=m.addedNodes;
    for(var j=0;j<added.length&&moPending.length<160;j++){
     var n=added[j];
     if(n&&n.nodeType===1&&n.id!==SID&&n.id!==TID&&n.id!==VID&&n.id!==RID&&n.id!==PID&&!SKIP_TAGS[n.tagName]){
      if(seen){if(!seen.has(n)){seen.add(n);moPending.push(n);}}
      else moPending.push(n);
     }
    }
   }
   if(!moPending.length)return;
   scheduleFlushMutations();
  });
  mo.observe(document.body,{childList:true,subtree:true,attributes:true,attributeFilter:['class','style']});
 }
 function watchPendingSheets(){
  try{
   var links=document.querySelectorAll('link[rel="stylesheet"]');
   for(var i=0;i<links.length;i++){
    var lk=links[i];
    if(!lk.sheet&&!lk.__axWatched){
     lk.__axWatched=true;
     lk.addEventListener('load',function(){
      if(st.light||st.mode==='off'){suppressDarkCss();return;}
      if(!st.on)return;
      promoteDarkCss();
      if(st.autoSkip&&!(st.nativeDark&&!st.nativeFallback))detectAlreadyDarkOnce(true);
      if(st.mode==='smart'&&!(st.nativeDark&&!st.nativeFallback)&&!st.autoNative&&document.body){
       rewriteStyleSheets();
       if(!isActivelyScrolling())runSmartRemap([document.body],true);
      }
     },{once:true});
    }
   }
  }catch(e){}
 }
 var themeRecheckTimer=0,lateNativeTimer=0,loadHooked=false;
 function avgGradientLum(bgi){
  if(!bgi||bgi==='none'||bgi.indexOf('gradient(')<0)return -1;
  var ms=bgi.match(/rgba?\([^)]+\)|hsla?\([^)]+\)|color\([^)]+\)|ok(?:lch|lab)\([^)]+\)|#[0-9a-fA-F]{3,8}\b|\b(?:white|black)\b/gi);
  if(!ms||!ms.length)return -1;
  var sum=0,cnt=0;
  for(var i=0;i<ms.length;i++){
   var c=parseAnyColor(ms[i]);
   if(c&&c.a>=0.40){sum+=c.lum;cnt++;}
  }
  return cnt?sum/cnt:-1;
 }
 function surfaceLumOf(cs){
  if(!cs)return -1;
  var bg=parseCol(cs.backgroundColor);
  if(bg&&bg.a>=0.45)return bg.lum;
  return avgGradientLum(cs.backgroundImage||'');
 }
 function sampleNativeBrightness(viewportOnly,ignoreInlineDark){
  var pre=document.getElementById('__ax_pre_dark'),psh=window.__axPreDarkSheet||null,sid=document.getElementById(SID),vid=document.getElementById(VID),rid=document.getElementById(RID),pid=document.getElementById(PID),lite=document.getElementById('__axLiteDark');
  var preWas=pre?pre.disabled:false,pshWas=psh?psh.disabled:false,sidWas=sid?sid.disabled:false,vidWas=vid?vid.disabled:false,ridWas=rid?rid.disabled:false,pidWas=pid?pid.disabled:false,liteWas=lite?lite.disabled:false;
  var rootLum=-1,darkPts=0,brightPts=0,vpCount=0,lightText=0,darkText=0,cssColorSchemeDark=false;
  var swapped=[];
  function tempReveal(el){
   if(!ignoreInlineDark||!el||!el.hasAttribute||!el.hasAttribute(ATTR))return;
   var saved=origMap?origMap.get(el):null;
   var curBg=el.style.getPropertyValue('background-color'),curBgP=el.style.getPropertyPriority('background-color');
   var curBgi=el.style.getPropertyValue('background-image'),curBgiP=el.style.getPropertyPriority('background-image');
   var curFg=el.style.getPropertyValue('color'),curFgP=el.style.getPropertyPriority('color');
   swapped.push([el,curBg,curBgP,curBgi,curBgiP,curFg,curFgP]);
   if(saved&&saved.bg!==undefined)el.style.setProperty('background-color',saved.bg,saved.bgP||'');else el.style.removeProperty('background-color');
   if(saved&&saved.bgi!==undefined)el.style.setProperty('background-image',saved.bgi,saved.bgiP||'');else el.style.removeProperty('background-image');
   if(saved&&saved.fg!==undefined)el.style.setProperty('color',saved.fg,saved.fgP||'');else el.style.removeProperty('color');
  }
  try{
   if(pre)pre.disabled=true;
   if(psh)psh.disabled=true;
   if(sid)sid.disabled=true;
   if(vid)vid.disabled=true;
   if(rid)rid.disabled=true;
   if(pid)pid.disabled=true;
   if(lite)lite.disabled=true;
   var de=document.documentElement,bd=document.body;
   if(de){
    try{
     var dcs=getComputedStyle(de);
     var sch=(dcs.colorScheme||'').toLowerCase();
     if(sch==='dark'||/^dark\b/.test(sch))cssColorSchemeDark=true;
    }catch(e){}
   }
   var roots=[bd,de];
   if(bd){
    var shells=bd.querySelectorAll('#__next,#root,#app,main,[role="main"]');
    for(var si=0;si<shells.length&&si<6;si++)roots.push(shells[si]);
    var ch=bd.children;
    var vw=innerWidth||360,vh=innerHeight||640;
    for(var ci=0;ci<ch.length&&ci<6;ci++){
     var ce=ch[ci];
     if(!ce||ce.id===TID||SKIP_TAGS[ce.tagName])continue;
     var cr=ce.getBoundingClientRect();
     if(cr.width>=vw*0.55&&cr.height>=vh*0.35)roots.push(ce);
    }
   }
   for(var i=0;i<roots.length;i++){
    var rt=roots[i];
    if(!rt)continue;
    tempReveal(rt);
    var rlum=surfaceLumOf(getComputedStyle(rt));
    if(rlum>=0){
     if(rootLum<0||(i>=2&&rlum<0.30))rootLum=rlum;
     if(rootLum>=0&&rootLum<0.30)break;
    }
   }
   var skipCtrl={BUTTON:1,A:1,INPUT:1,SELECT:1,TEXTAREA:1,IMG:1,VIDEO:1,CANVAS:1,SVG:1,PICTURE:1,IFRAME:1};
   if(document.elementsFromPoint&&innerWidth>60&&innerHeight>120){
    var xs=[0.12,0.37,0.63,0.88],ys=[0.10,0.35,0.62,0.86];
    for(var yi=0;yi<ys.length;yi++){
     for(var xi=0;xi<xs.length;xi++){
      var els=document.elementsFromPoint(Math.round(innerWidth*xs[xi]),Math.round(innerHeight*ys[yi]));
      for(var k=0;k<els.length&&k<8;k++){
       var el=els[k];
       if(!el||el.id===TID||SKIP_TAGS[el.tagName]||skipCtrl[el.tagName])continue;
       if(!ignoreInlineDark&&el.hasAttribute(ATTR))continue;
       var rl=el.getAttribute('role')||'';
       if(rl==='button'||rl==='tab'||rl==='switch')continue;
       var r=el.getBoundingClientRect();
       if(r.width<110&&r.height<56)continue;
       tempReveal(el);
       var cs=getComputedStyle(el);
       if(!cs||cs.display==='none'||cs.visibility==='hidden'||parseFloat(cs.opacity)<0.25)continue;
       var slum=surfaceLumOf(cs);
       if(slum>=0){
        vpCount++;
        if(slum<0.30)darkPts++;
        else if(slum>0.52)brightPts++;
        break;
       }
      }
     }
    }
   }
   if(bd){
    var tx=bd.querySelectorAll('h1,h2,h3,h4,p,li,a,span,td,article');
    var tlen=tx.length,stride=tlen>36?Math.ceil(tlen/36):1,checked=0;
    for(var ti=0;ti<tlen&&checked<36;ti+=stride){
     var te=tx[ti];
     if(!te||(!ignoreInlineDark&&te.hasAttribute(ATTR)))continue;
     if(te.closest&&te.closest('button,input,select,textarea,[role="button"]'))continue;
     var txt=te.textContent;
     if(!txt||txt.trim().length<4)continue;
     var tr=te.getBoundingClientRect();
     if(tr.width<16||tr.height<10||tr.bottom<0||tr.top>(innerHeight||800)*2.5)continue;
     tempReveal(te);
     var tcs=getComputedStyle(te);
     if(!tcs||tcs.display==='none'||tcs.visibility==='hidden'||parseFloat(tcs.opacity)<0.25)continue;
     var tc=parseCol(tcs.color);
     if(!tc)continue;
     checked++;
     if(tc.lum>0.52)lightText++;
     else if(tc.lum<0.40)darkText++;
    }
   }
  }catch(e){}
  finally{
   for(var sw=swapped.length-1;sw>=0;sw--){
    var it=swapped[sw],el=it[0];
    try{
     if(it[1])el.style.setProperty('background-color',it[1],it[2]||'');else el.style.removeProperty('background-color');
     if(it[3])el.style.setProperty('background-image',it[3],it[4]||'');else el.style.removeProperty('background-image');
     if(it[5])el.style.setProperty('color',it[5],it[6]||'');else el.style.removeProperty('color');
    }catch(e){}
   }
   if(pre)pre.disabled=preWas;
   if(psh)psh.disabled=pshWas;
   if(sid)sid.disabled=sidWas;
   if(vid)vid.disabled=vidWas;
   if(rid)rid.disabled=ridWas;
   if(pid)pid.disabled=pidWas;
   if(lite)lite.disabled=liteWas;
  }
  var darkRatio=vpCount>0?darkPts/vpCount:0;
  var brightRatio=vpCount>0?brightPts/vpCount:0;
  var hasBrightMajority=(rootLum>0.52&&darkRatio<0.55)
   ||(vpCount>=4&&brightRatio>=0.38)
   ||(rootLum<0&&vpCount===0&&darkText>=2&&darkText>lightText)
   ||(darkText>=5&&darkText>=lightText*2&&brightRatio>=0.22);
  return {rootLum:rootLum,darkPts:darkPts,brightPts:brightPts,vpCount:vpCount,darkRatio:darkRatio,brightRatio:brightRatio,lightText:lightText,darkText:darkText,cssColorSchemeDark:cssColorSchemeDark,hasBrightMajority:hasBrightMajority};
 }
 function verifyNativeDark(){
  if(!st.on||!st.nativeDark||st.nativeFallback||st.mode==='nativeOnly')return;
  var hostNow=(location.hostname||'').toLowerCase();
  if(hostNow==='youtube.com'||hostNow==='m.youtube.com'||hostNow.endsWith('.youtube.com')){
   scanNativeBrightOverlays();
   return;
  }
  function check(){
   if(!st.on||!st.nativeDark||st.nativeFallback||st.mode==='nativeOnly')return;
   try{
    var s=sampleNativeBrightness(false,false);
    if(s.hasBrightMajority){st.nativeFallback=true;render(true);}
    else{scanNativeBrightOverlays();}
   }catch(e){}
  }
  if(nativeCheckTimer){clearTimeout(nativeCheckTimer);nativeCheckTimer=0;}
  function sched(){nativeCheckTimer=setTimeout(function(){check();if(st.on&&st.nativeDark&&!st.nativeFallback&&st.mode!=='nativeOnly'){nativeCheckTimer=setTimeout(function(){check();if(st.on&&st.nativeDark&&!st.nativeFallback&&st.mode!=='nativeOnly'){nativeCheckTimer=setTimeout(check,1100);}},700);}},160);}
  if(document.readyState!=='loading'){sched();}
  else{document.addEventListener('DOMContentLoaded',sched,{once:true});}
 }
 function isPageNativelyDark(ignoreInlineDark){
  try{
   var metaScheme=document.querySelector('meta[name="color-scheme"]');
   var schemeContent=(metaScheme&&metaScheme.getAttribute('content')||'').toLowerCase();
   var declaresDarkOnly=/^\s*dark\s*$/i.test(schemeContent);
   var metaTheme=document.querySelector('meta[name="theme-color"]');
   var tc=metaTheme?parseAnyColor(metaTheme.getAttribute('content')||''):null;
   var darkThemeColor=!!(tc&&tc.a>=0.6&&tc.lum<0.26);
   var de=document.documentElement,bd=document.body;
   var cls=((de&&de.className||'')+' '+(bd&&bd.className||'')).toLowerCase();
   var attrDark=false;
   if(de){
    var dt=(de.getAttribute('data-theme')||de.getAttribute('data-color-mode')||de.getAttribute('data-bs-theme')||de.getAttribute('data-mode')||de.getAttribute('data-mantine-color-scheme')||'').toLowerCase();
    if(dt.indexOf('dark')>=0||dt==='night'||de.hasAttribute('dark')||de.classList.contains('skin-theme-clientpref-night'))attrDark=true;
   }
   if(!attrDark&&/(^|\s)(dark|theme-dark|dark-mode|dark-theme|night|sl-theme-dark|chakra-ui-dark)(\s|$)/.test(cls))attrDark=true;
   var s=sampleNativeBrightness(false,!!ignoreInlineDark);
   if(s.hasBrightMajority)return false;
   var darkTextDominates=s.darkText>=4&&s.darkText>s.lightText*1.8;
   if(s.vpCount>=4&&s.darkRatio>=0.62&&s.brightRatio<=0.25&&!darkTextDominates)return true;
   if(s.rootLum>=0&&s.rootLum<0.28&&s.brightRatio<=0.28&&!darkTextDominates)return true;
   if(s.lightText>=4&&s.lightText>=s.darkText*2&&((s.rootLum>=0&&s.rootLum<0.36)||s.darkRatio>=0.50))return true;
   if((declaresDarkOnly||s.cssColorSchemeDark||attrDark||darkThemeColor)&&s.brightRatio<=0.25&&((s.rootLum>=0&&s.rootLum<0.36)||s.darkRatio>=0.50||(s.lightText>=3&&s.lightText>s.darkText)))return true;
   return false;
  }catch(e){return false;}
 }
 function detectAlreadyDarkOnce(allowRecheck){
  if(!st.on||(st.nativeDark&&!st.nativeFallback)||!st.autoSkip||st.mode==='nativeOnly')return;
  if(!allowRecheck&&touched.length>0&&!st.autoNative)return;
  var isDark=isPageNativelyDark(!!allowRecheck&&touched.length>0);
  if(isDark!==st.autoNative){st.autoNative=isDark;render(true);}
 }
 function scheduleThemeRecheck(){
  if(themeRecheckTimer)clearTimeout(themeRecheckTimer);
  themeRecheckTimer=setTimeout(function(){
   themeRecheckTimer=0;
   if(st.on&&st.mode==='smart'&&st.autoSkip&&!(st.nativeDark&&!st.nativeFallback))detectAlreadyDarkOnce(true);
  },180);
 }
 function scheduleLateNativeCheck(){
  if(lateNativeTimer)clearTimeout(lateNativeTimer);
  lateNativeTimer=setTimeout(function(){
   lateNativeTimer=0;
   if(st.on&&st.mode==='smart'&&st.autoSkip&&!(st.nativeDark&&!st.nativeFallback)&&!st.autoNative){
    detectAlreadyDarkOnce(true);
   }
  },450);
  if(!loadHooked){
   loadHooked=true;
   window.addEventListener('load',function(){
    if(st.on&&st.mode==='smart'&&st.autoSkip&&!(st.nativeDark&&!st.nativeFallback)&&!st.autoNative){
     detectAlreadyDarkOnce(true);
     setTimeout(function(){
      if(st.on&&st.mode==='smart'&&st.autoSkip&&!(st.nativeDark&&!st.nativeFallback)&&!st.autoNative)detectAlreadyDarkOnce(true);
     },450);
    }
   },{once:true});
  }
 }
 var lastCfgSig='';
 function render(fromDetect,preserveTouched){
  var lite=document.getElementById('__axLiteDark');
  if(lite)lite.remove();
  syncWikiTheme();
  if(!st.on&&!st.light){dropPreDark();restoreElements();restoreSuppressedDarkCss();setTintOverlay(false,0,0);setCss('');return;}
  if(st.light||st.mode==='off'){dropPreDark();restoreElements();setTintOverlay(false,0,0);setCss(':root{color-scheme:light!important;}');suppressDarkCss();watchPendingSheets();return;}
  restoreSuppressedDarkCss();
  if(!fromDetect&&!preserveTouched&&!(st.nativeDark&&!st.nativeFallback)&&st.autoSkip&&st.mode!=='nativeOnly'&&document.readyState!=='loading'){
   st.autoNative=isPageNativelyDark(touched.length>0);
  }
  if((st.nativeDark&&!st.nativeFallback)||st.autoNative||st.mode==='nativeOnly'){
   dropPreDark();restoreElements();setTintOverlay(st.preset==='sepia'||st.gs>0.02,st.sp,st.gs);setCss(buildNativeGuardCss());
   promoteDarkCss();
   startHeadObserver();
   if(st.mode!=='nativeOnly'){
    if(st.nativeDark&&!st.nativeFallback){
     verifyNativeDark();
     if(document.body){scanNativeBrightOverlays();startObserver();}
    }
   }
   return;
  }
  if(st.mode==='filter'){restoreElements();setTintOverlay(false,0,0);setCss(buildFilterCss());dropPreDark();return;}
  setCss(buildSmartCss());
  if(!preserveTouched&&touched.length>0)restoreElements();
  promoteDarkCss();
  rewriteStyleSheets();
  watchPendingSheets();
  setTintOverlay(true,st.sp,st.gs);
  startHeadObserver();
  if(st.autoSkip)scheduleLateNativeCheck();
  if(document.body){runSmartRemap();startObserver();}
  else if(!preDropTimer){preDropTimer=setTimeout(function(){preDropTimer=0;if(document.body&&st.on&&st.mode==='smart'&&!(st.nativeDark&&!st.nativeFallback)&&!st.autoNative){rewriteStyleSheets();runSmartRemap([document.body],true);}dropPreDark();},2200);}
 }
 function apply(cfg){
  if(!cfg||typeof cfg!=='object')return;
  var sig='';
  try{sig=JSON.stringify(cfg);}catch(e){}
  var sameCfg=sig&&sig===lastCfgSig;
  if(sameCfg){
   syncWikiTheme();
   if(st.on&&!(st.nativeDark&&!st.nativeFallback)&&st.mode==='smart'){
    if(st.autoSkip)detectAlreadyDarkOnce(true);
    if(!st.autoNative){
     setCss(buildSmartCss());
     promoteDarkCss();
     rewriteStyleSheets();
     watchPendingSheets();
     if(document.body){runSmartRemap();startObserver();}
    }
   }else if(st.on&&st.nativeDark&&!st.nativeFallback&&st.mode!=='nativeOnly'){
    if(document.body){scanNativeBrightOverlays();startObserver();}
    verifyNativeDark();
   }
   return;
  }
  lastCfgSig=sig;
  if(nativeCheckTimer){clearTimeout(nativeCheckTimer);nativeCheckTimer=0;}
  var prevFallback=st.nativeFallback;
  st.on=!!cfg.on;st.light=!!cfg.light;st.mode=cfg.mode||'smart';st.nativeDark=!!cfg.nativeDark;
  st.nativeFallback=st.on&&st.nativeDark?prevFallback:false;
  st.autoSkip=cfg.autoSkip!==undefined?!!cfg.autoSkip:true;st.autoNative=false;
  if(cfg.preset)st.preset=cfg.preset;if(cfg.bg)st.bg=cfg.bg;if(cfg.sf)st.sf=cfg.sf;if(cfg.cd)st.cd=cfg.cd;if(cfg.bd)st.bd=cfg.bd;
  if(cfg.fg)st.fg=cfg.fg;if(cfg.mu)st.mu=cfg.mu;if(cfg.lk)st.lk=cfg.lk;if(cfg.vl)st.vl=cfg.vl;if(cfg.sel)st.sel=cfg.sel;
  if(typeof cfg.br==='number')st.br=cfg.br;if(typeof cfg.ct==='number')st.ct=cfg.ct;if(typeof cfg.sp==='number')st.sp=cfg.sp;
  if(typeof cfg.gs==='number')st.gs=cfg.gs;if(typeof cfg.img==='number')st.img=cfg.img;
  if(cfg.tb!==undefined)st.tb=!!cfg.tb;if(cfg.bt!==undefined)st.bt=!!cfg.bt;if(cfg.ii!==undefined)st.ii=!!cfg.ii;
  if(st.on||st.light)hookMatchMedia();render(false,false);
 }
 window.__aurexDarkApply=apply;
 try{var h=location.hostname||'';var pre=window.__axPreDarkCfg;var raw=(pre&&pre.h===h&&pre.raw)?pre.raw:'';if(!raw){var B=window.AurexDark;if(B&&typeof B.cfg==='function')raw=B.cfg(h);}if(raw)apply(JSON.parse(raw));}catch(e){}
 if(document.readyState==='loading'){
  document.addEventListener('DOMContentLoaded',function(){
   syncWikiTheme();
   if(st.light||st.mode==='off'){suppressDarkCss();watchPendingSheets();return;}
   if(!st.on)return;
   if(st.mode==='nativeOnly')return;
   if((st.nativeDark&&!st.nativeFallback)||st.autoNative){
    if(st.nativeDark&&!st.nativeFallback){scanNativeBrightOverlays();startObserver();verifyNativeDark();}
    return;
   }
   promoteDarkCss();watchPendingSheets();
   if(st.autoSkip){detectAlreadyDarkOnce(true);scheduleLateNativeCheck();}
   if(!st.autoNative&&st.mode==='smart'){rewriteStyleSheets();runSmartRemap();startObserver();}
  },{once:true});
 }
}catch(e){}
})();''';
}
