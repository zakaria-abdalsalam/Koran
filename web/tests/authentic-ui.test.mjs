import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import esbuild from 'esbuild';

const webRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const androidRoot = path.resolve(webRoot, '..');

const read = (p) => fs.readFileSync(p, 'utf8');

function extractRule(css, selector) {
    const escaped = selector.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
    const re = new RegExp(`(?:^|[},\\s])${escaped}\\s*(?:,[^{]*)?\\{([^}]*)\\}`, 's');
    const m = re.exec(css);
    assert.ok(m, `Missing CSS rule for ${selector}`);
    return m[1];
}

function assertNoThemeArtifacts(source, label) {
    for (const forbidden of ['sepia', 'dark', 'cycleTheme', 'setThemeMode', 'quran_theme', 'تبديل المظهر']) {
        assert.ok(
            !source.toLowerCase().includes(forbidden.toLowerCase()),
            `${label} must not contain theme artifact "${forbidden}"`,
        );
    }
}

test('design-mobile.css uses single ivory paper #faf6ee with no themes and explicit page backgrounds', () => {
    const css = read(path.join(webRoot, 'src/design-mobile.css')).toLowerCase();

    assertNoThemeArtifacts(css, 'design-mobile.css');
    assert.ok(!css.includes('data-theme'), 'design-mobile.css must not contain data-theme selectors');
    assert.match(css, /#faf6ee/, 'Expected single ivory paper background #faf6ee');

    const textPageRule = extractRule(css, '.qm-book .wq-text-page');
    assert.ok(!textPageRule.includes('mushaf-frame'), '.wq-text-page must not render heavy mushaf-frame background');
    assert.match(textPageRule, /background(?:-color)?\s*:\s*var\(--qm-bg\)/, '.wq-text-page must declare background var(--qm-bg)');

    const bookPagesRule = extractRule(css, '.qm-book-pages');
    assert.match(bookPagesRule, /background(?:-color)?\s*:\s*var\(--qm-bg\)/, '.qm-book-pages must declare background var(--qm-bg)');
    assert.match(bookPagesRule, /touch-action\s*:\s*none/, '.qm-book-pages must keep touch-action: none');

    const stageRule = extractRule(css, '.qm-reader-stage');
    assert.match(stageRule, /touch-action\s*:\s*none/, '.qm-reader-stage must keep touch-action: none');

    const facRule = extractRule(css, '.wq-facsimile');
    assert.match(facRule, /inset\s*:\s*0\s*;/, '.wq-facsimile must fill the page with inset: 0');
    assert.match(facRule, /background(?:-color)?\s*:\s*var\(--qm-bg\)/, '.wq-facsimile must declare background var(--qm-bg)');
    assert.ok(!facRule.includes('isolation'), '.wq-facsimile must not isolate mix-blend-mode');

    const leafRule = extractRule(css, '.wq-leaf-front');
    assert.match(leafRule, /background(?:-color)?\s*:\s*var\(--qm-bg\)/, '.wq-leaf-front must declare background var(--qm-bg)');
    const leafBackRule = css.match(/\.wq-leaf-front\s*,\s*\.wq-leaf-back\s*\{([^}]*)\}/s)?.[1]
        ?? extractRule(css, '.wq-leaf-back');
    assert.match(leafBackRule, /background(?:-color)?\s*:\s*var\(--qm-bg\)/, '.wq-leaf-back must declare background var(--qm-bg)');

    const bookRule = extractRule(css, '.qm-book');
    assert.ok(!bookRule.includes('isolation'), '.qm-book must not isolate mix-blend-mode');

    const imgRule = extractRule(css, '.wq-page-image');
    assert.match(imgRule, /mix-blend-mode\s*:\s*multiply/, 'Expected multiply blend mode on .wq-page-image');
    assert.match(imgRule, /position\s*:\s*relative/, 'Expected position: relative on .wq-page-image');
    assert.match(imgRule, /z-index\s*:\s*1\b/, 'Expected z-index: 1 on .wq-page-image');
    assert.ok(!css.includes('mix-blend-mode: lighten') && !css.includes('mix-blend-mode:lighten'), 'Must not include dark lighten blend mode');
    assert.ok(!css.includes('invert('), 'Must not include dark invert filter');

    const verseRule = extractRule(css, '.qm-app .wq-verse-region');
    assert.match(verseRule, /z-index\s*:\s*0\b/, 'Expected z-index: 0 on .wq-verse-region');
    assert.match(verseRule, /touch-action\s*:\s*none/, '.wq-verse-region must keep touch-action: none');

    const dockRule = extractRule(css, '.qm-audio-dock');
    const dockHeight = /height\s*:\s*(\d+)px/.exec(dockRule);
    assert.ok(dockHeight, 'Expected explicit pixel height on .qm-audio-dock');
    assert.ok(Number(dockHeight[1]) <= 44, `Expected compact .qm-audio-dock height <= 44px, got ${dockHeight[1]}px`);

    const navRule = extractRule(css, '.qm-bottom-nav');
    const navHeight = /height\s*:\s*(\d+)px/.exec(navRule);
    assert.ok(navHeight, 'Expected explicit pixel height on .qm-bottom-nav');
    assert.ok(Number(navHeight[1]) <= 52, `Expected quiet .qm-bottom-nav height <= 52px, got ${navHeight[1]}px`);
});

test('MainActivity and styles.xml lock native system bars to ivory paper #FAF6EE without themes', () => {
    const java = read(path.join(androidRoot, 'android/app/src/main/java/com/modelsoft/quran/MainActivity.java'));
    assertNoThemeArtifacts(java, 'MainActivity.java');
    assert.match(java, /#FAF6EE/, 'Expected ivory paper #FAF6EE in MainActivity.java');
    assert.match(java, /setStatusBarColor/, 'Expected status bar color locked in MainActivity.java');
    assert.match(java, /setNavigationBarColor/, 'Expected navigation bar color locked in MainActivity.java');

    const styles = read(path.join(androidRoot, 'android/app/src/main/res/values/styles.xml'));
    assert.match(styles, /android:windowBackground">#FAF6EE</, 'Expected windowBackground #FAF6EE in styles.xml');
    assert.match(styles, /android:statusBarColor">#FAF6EE</, 'Expected statusBarColor #FAF6EE in styles.xml');
    assert.match(styles, /android:navigationBarColor">#FAF6EE</, 'Expected navigationBarColor #FAF6EE in styles.xml');
    assert.match(styles, /android:windowLightStatusBar">true</, 'Expected windowLightStatusBar true in styles.xml');
    assert.match(styles, /android:windowLightNavigationBar">true</, 'Expected windowLightNavigationBar true in styles.xml');
});

test('App.tsx removes theme switching and keeps exact 900/1437 page aspect ratio', () => {
    const tsx = read(path.join(webRoot, 'src/App.tsx'));
    assertNoThemeArtifacts(tsx, 'App.tsx');
    assert.ok(!tsx.includes('data-theme'), 'App.tsx must not render data-theme attribute');
    assert.match(tsx, /900\s*\/\s*1437/, 'Expected exact 900 / 1437 Mushaf page ratio in App.tsx');
});

test('Ultimate Edition typography, ornaments, expanded player, scrubber, and juz grid are wired cleanly', () => {
    const css = read(path.join(webRoot, 'src/design-mobile.css'));
    const app = read(path.join(webRoot, 'src/App.tsx'));
    const rec = read(path.join(webRoot, 'src/recitation.tsx'));
    const ornPath = path.join(webRoot, 'src/mushaf-ornaments.tsx');
    assert.ok(fs.existsSync(ornPath), 'Expected src/mushaf-ornaments.tsx to exist');
    const orn = read(ornPath);

    // Thmanyah Sans 400 / 500 / 700 @font-face declarations
    assert.match(
        css,
        /font-family\s*:\s*['"]Thmanyah Sans['"][^}]*thmanyahsans-Regular\.otf[^}]*font-weight\s*:\s*400/s,
        'Expected Thmanyah Sans 400 @font-face using thmanyahsans-Regular.otf',
    );
    assert.match(
        css,
        /font-family\s*:\s*['"]Thmanyah Sans['"][^}]*thmanyahsans-Medium\.otf[^}]*font-weight\s*:\s*500/s,
        'Expected Thmanyah Sans 500 @font-face using thmanyahsans-Medium.otf',
    );
    assert.match(
        css,
        /font-family\s*:\s*['"]Thmanyah Sans['"][^}]*thmanyahsans-Bold\.otf[^}]*font-weight\s*:\s*700/s,
        'Expected Thmanyah Sans 700 @font-face using thmanyahsans-Bold.otf',
    );
    assert.match(css, /font-family\s*:\s*['"]Thmanyah Sans['"]/, 'Expected Thmanyah Sans used as primary UI font');

    // Ornaments and metadata exports
    for (const sym of ['Shamsa16', 'SurahSeal12', 'LtrNum', 'KaabaIcon', 'MadinahIcon', 'WAVE_BARS', 'MAKKI_SURAS', 'SAJDAH_VERSES', 'hizbForPage', 'highlightArabicMatch', 'toArabicDigits']) {
        assert.match(orn, new RegExp(`export\\s+(?:function|const)\\s+${sym}\\b`), `Expected export ${sym} in mushaf-ornaments.tsx`);
    }

    // ExpandedRecitationSheet wired in recitation.tsx and App.tsx
    assert.match(rec, /export\s+function\s+ExpandedRecitationSheet\b/, 'Expected ExpandedRecitationSheet export in recitation.tsx');
    assert.match(app, /<ExpandedRecitationSheet\b/, 'Expected ExpandedRecitationSheet rendered in App.tsx');

    // Shamsa16, SurahSeal12, LtrNum used in UI
    assert.match(app + rec, /<Shamsa16\b/, 'Expected Shamsa16 used in UI');
    assert.match(app, /<SurahSeal12\b/, 'Expected SurahSeal12 used in App.tsx');
    assert.match(app + rec, /<LtrNum\b/, 'Expected LtrNum used in UI');

    // Quick page scrubber & 30-juz interactive grid
    assert.match(app, /qm-scrubber-row/, 'Expected quick page scrubber row in App.tsx');
    assert.match(app, /qm-scrub-range/, 'Expected interactive page scrubber range input in App.tsx');
    assert.match(app, /qm-juz-grid/, 'Expected 30-juz interactive grid in App.tsx');

    // Craft-floor §35: zero one-sided border-inline-start on bookmark / khatmah / continue cards
    const bookmarkCardRule = extractRule(css, '.qm-bookmark-card');
    assert.ok(!/border-inline-start\s*:/.test(bookmarkCardRule), '.qm-bookmark-card must not use one-sided border-inline-start');
    assert.match(bookmarkCardRule, /border\s*:\s*1px\s+solid/, '.qm-bookmark-card must use full uniform border');
    const resultCardRule = extractRule(css, '.qm-result-card');
    assert.ok(!/border-inline-start\s*:/.test(resultCardRule), '.qm-result-card must not use one-sided border-inline-start');
    assert.ok(!/\.qm-bookmark-card[^{]*\{[^}]*border-inline-start/.test(css), 'No border-inline-start allowed on bookmark cards');
    assert.ok(!/\.qm-khatmah-card[^{]*\{[^}]*border-inline-start/.test(css), 'No border-inline-start allowed on khatmah card');
});

test('UI copy stays calm and free of redundant promotional or technical phrases', () => {
    const rec = read(path.join(webRoot, 'src/recitation.tsx'));
    const app = read(path.join(webRoot, 'src/App.tsx'));
    const forbidden = [
        'تلاوة متزامنة',
        'حفص عن عاصم',
        'بجيل تحويل',
        'صوت نقي',
        'أوفلاين',
        'اضغط تشغيل للاستماع المتزامن',
    ];
    for (const [label, source] of [
        ['recitation.tsx', rec],
        ['App.tsx', app],
    ]) {
        for (const phrase of forbidden) {
            assert.ok(
                !source.includes(phrase),
                `${label} must not contain redundant UI copy "${phrase}"`,
            );
        }
    }
});

test('play button icon is centered via direct child selector .qm-play-ring > svg and static .qm-play-core svg', () => {
    const css = read(path.join(webRoot, 'src/design-mobile.css'));
    assert.ok(!/\.qm-play-ring\s+svg\s*\{/.test(css), 'Must not use broad descendant selector ".qm-play-ring svg {"');
    assert.match(css, /\.qm-play-ring\s*>\s*svg\s*\{/, 'Expected direct child selector ".qm-play-ring > svg"');
    const coreSvgRule = extractRule(css, '.qm-play-core svg');
    assert.match(coreSvgRule, /position\s*:\s*static\b/, 'Expected position: static on .qm-play-core svg');
});

test('expanded player controls use dir=ltr and icons.tsx uses IconRotate2/IconRotateClockwise2 instead of IconRewind*10', () => {
    const rec = read(path.join(webRoot, 'src/recitation.tsx'));
    const icons = read(path.join(webRoot, 'src/icons.tsx'));
    assert.match(rec, /className=['"]qm-player-ctrls['"][^>]*dir=['"]ltr['"]/, 'Expected dir="ltr" on .qm-player-ctrls');
    assert.ok(!icons.includes('IconRewindBackward10'), 'icons.tsx must not import IconRewindBackward10');
    assert.ok(!icons.includes('IconRewindForward10'), 'icons.tsx must not import IconRewindForward10');
    assert.match(icons, /\bIconRotate2\b/, 'Expected IconRotate2 in icons.tsx');
    assert.match(icons, /\bIconRotateClockwise2\b/, 'Expected IconRotateClockwise2 in icons.tsx');
    assert.match(icons, /\bIconClock\b/, 'Expected IconClock for timer icon in icons.tsx');
    assert.ok(!icons.includes('SurahMedallion'), 'Dead SurahMedallion should be removed from icons.tsx');
});

test('bottom navigation renders icons while staying <= 52px tall', () => {
    const css = read(path.join(webRoot, 'src/design-mobile.css'));
    const app = read(path.join(webRoot, 'src/App.tsx'));
    const navMatch = /<nav\s+className=['"]qm-bottom-nav['"][\s\S]*?<\/nav>/.exec(app);
    assert.ok(navMatch, 'Expected .qm-bottom-nav element in App.tsx');
    assert.match(navMatch[0], /<Icon\b/, 'Expected <Icon /> inside .qm-bottom-nav');
    const navRule = extractRule(css, '.qm-bottom-nav');
    const navHeight = /height\s*:\s*(\d+)px/.exec(navRule);
    assert.ok(navHeight && Number(navHeight[1]) <= 52, `Expected .qm-bottom-nav height <= 52px, got ${navHeight?.[1]}px`);
});

test('sub-screen return buttons use book icon instead of next arrow', () => {
    const app = read(path.join(webRoot, 'src/App.tsx'));
    const backButtons = app.match(/<button[^>]*className=['"]qm-sec-back['"][\s\S]*?<\/button>/g) || [];
    assert.ok(backButtons.length >= 3, `Expected at least 3 qm-sec-back buttons, found ${backButtons.length}`);
    for (const btn of backButtons) {
        assert.ok(!/name=['"]next['"]/.test(btn), `qm-sec-back button must not use icon "next": ${btn}`);
        assert.match(btn, /name=['"]book['"]/, `qm-sec-back button must use icon "book": ${btn}`);
    }
});

test('UI copy replaces middle-dot character with .qm-sep-dot component', () => {
    const css = read(path.join(webRoot, 'src/design-mobile.css'));
    const rec = read(path.join(webRoot, 'src/recitation.tsx'));
    const app = read(path.join(webRoot, 'src/App.tsx'));
    assert.match(css, /\.qm-sep-dot\s*\{/, 'Expected .qm-sep-dot CSS rule');
    assert.ok(!rec.includes('·'), 'recitation.tsx must not contain raw "·" separator');
    assert.ok(!app.includes('·'), 'App.tsx must not contain raw "·" separator');
    assert.match(rec, /qm-sep-dot/, 'Expected qm-sep-dot used in recitation.tsx');
    assert.match(app, /qm-sep-dot/, 'Expected qm-sep-dot used in App.tsx');
});

test('highlightArabicMatch matches Uthmani orthography accurately', async () => {
    const ornPath = path.join(webRoot, 'src/mushaf-ornaments.tsx');
    const transformed = await esbuild.transform(read(ornPath), {
        loader: 'tsx',
        format: 'esm',
        jsx: 'transform',
        jsxFactory: '__h',
        jsxFragment: '__Frag',
    });
    const code = `const __h = (type, props, ...children) => ({ type, props: { ...(props || {}), children: children.length === 1 ? children[0] : children } }); const __Frag = Symbol('Fragment');\n`
        + transformed.code.replace(/^import\s+React\s+from\s+['"]react['"];?\n?/m, '');
    const modUrl = `data:text/javascript;base64,${Buffer.from(code).toString('base64')}`;
    const { highlightArabicMatch } = await import(modUrl);

    const cases = [
        ['وَأَقِيمُوا۟ ٱلصَّلَوٰةَ وَءَاتُوا۟ ٱلزَّكَوٰةَ', 'الصلاة', 'ٱلصَّلَوٰةَ'],
        ['إِنَّ هَٰذَا ٱلْقُرْءَانُ يَهْدِى', 'القرآن', 'ٱلْقُرْءَانُ'],
        ['وَإِذْ يَرْفَعُ إِبْرَٰهِـۧمُ', 'إبراهيم', 'إِبْرَٰهِـۧمُ'],
        ['رَبِّ ٱلسَّمَٰوَٰتِ وَٱلْأَرْضِ', 'السماوات', 'ٱلسَّمَٰوَٰتِ'],
        ['وَٱدْخُلِى ٱلْجَنَّةَ', 'الجنه', 'ٱلْجَنَّةَ'],
        ['يَٰٓأَيُّهَا ٱلنَّاسُ ٱعْبُدُوا۟', 'يا أيها', 'يَٰٓأَيُّهَا'],
        ['بِسْمِ ٱللَّهِ ٱلرَّحْمَٰنِ ٱلرَّحِيمِ', 'الرحمن', 'ٱلرَّحْمَٰنِ'],
    ];

    for (const [text, query, expectedMark] of cases) {
        const result = highlightArabicMatch(text, query);
        assert.ok(Array.isArray(result), `Expected highlighted nodes array for query "${query}" in "${text}"`);
        const reconstructed = result.map((n) => (typeof n === 'string' ? n : n.props.children)).join('');
        assert.equal(reconstructed, text, `Reconstructed text must match original for query "${query}"`);
        const marks = result.filter((n) => n && typeof n === 'object' && n.type === 'mark').map((n) => n.props.children);
        assert.ok(marks.length >= 1, `Expected at least one <mark> for query "${query}" in "${text}"`);
        assert.equal(
            marks[0],
            expectedMark,
            `For query "${query}" in "${text}", expected <mark> "${expectedMark}", got "${marks[0]}"`,
        );
    }
});

test('search UX provides clear button, short-query warning, and playAndOpen opens mushaf player', () => {
    const css = read(path.join(webRoot, 'src/design-mobile.css'));
    const app = read(path.join(webRoot, 'src/App.tsx'));
    assert.match(css, /\.qm-search-clear\s*\{/, 'Expected .qm-search-clear CSS rule');
    assert.match(app, /qm-search-clear/, 'Expected qm-search-clear button in App.tsx');
    assert.match(app, /اكتب حرفين على الأقل للبحث/, 'Expected Arabic warning message for short search query');
    assert.match(app, /function\s+playAndOpen\b|const\s+playAndOpen\s*=/, 'Expected playAndOpen helper in App.tsx');
    assert.ok(!/onClick=\{\(\)\s*=>\s*recitation\.play\(\{/.test(app), 'Play buttons in index/search/sajdah must use playAndOpen instead of raw recitation.play');
    assert.match(app, /playAndOpen\(\{sura:\s*v\.sura/, 'Expected search listen button to call playAndOpen');
    assert.match(app, /playAndOpen\(\{sura:\s*s\.number/, 'Expected sura list listen button to call playAndOpen');
    assert.match(app, /playAndOpen\(\{sura:\s*sv\.sura/, 'Expected sajdah list listen button to call playAndOpen');
});

test('sep-dot is scoped away from broad span descendant selectors and hardened via .qm-app .qm-sep-dot', () => {
    const css = read(path.join(webRoot, 'src/design-mobile.css'));
    assert.ok(!/\.qm-audio-meta\s+span\s*\{/.test(css), 'Must not use broad descendant selector ".qm-audio-meta span {"');
    assert.ok(!/\.qm-result-head\s+span\s*\{/.test(css), 'Must not use broad descendant selector ".qm-result-head span {"');
    assert.ok(!/\.qm-juz-head\s+span\s*\{/.test(css), 'Must not use broad descendant selector ".qm-juz-head span {"');
    assert.match(css, /\.qm-audio-meta\s*>\s*span\s*\{/, 'Expected direct child selector ".qm-audio-meta > span"');
    assert.match(css, /\.qm-result-head\s*>\s*span\s*\{/, 'Expected direct child selector ".qm-result-head > span"');
    assert.match(css, /\.qm-juz-head\s*>\s*span\s*\{/, 'Expected direct child selector ".qm-juz-head > span"');

    const sepRule = extractRule(css, '.qm-app .qm-sep-dot');
    assert.match(sepRule, /display\s*:\s*inline-block\b/, 'Expected display: inline-block on .qm-app .qm-sep-dot');
    assert.match(sepRule, /width\s*:\s*3px\b/, 'Expected width: 3px on .qm-app .qm-sep-dot');
    assert.match(sepRule, /height\s*:\s*3px\b/, 'Expected height: 3px on .qm-app .qm-sep-dot');
    assert.match(sepRule, /padding\s*:\s*0\b/, 'Expected padding: 0 on .qm-app .qm-sep-dot');
    assert.match(sepRule, /border-radius\s*:\s*50%(?:\s|;|$)/, 'Expected border-radius: 50% on .qm-app .qm-sep-dot');
    assert.match(sepRule, /flex\s*:\s*0\s+0\s+3px\b/, 'Expected flex: 0 0 3px on .qm-app .qm-sep-dot');
});
