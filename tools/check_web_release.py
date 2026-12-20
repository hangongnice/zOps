"""Offline release checks for zOps. Output only file names and categories, never matched values."""
import json
import re
import sys
from html.parser import HTMLParser
from pathlib import Path
from urllib.parse import urlsplit, unquote
from collections import Counter

root = Path(__file__).resolve().parents[1]
web = root / 'web'
dist = web / 'dist'
issues = []
checked = Counter()
patterns = {
    'private-key': r'-----BEGIN (?:OPENSSH |RSA |EC |DSA |ENCRYPTED )?PRIVATE KEY-----(?:\s|\\[rnt])*[A-Za-z0-9+/=]{24}',
    'token-format': r'(?<![\w-])(?:sk-[a-zA-Z0-9_-]{25,}|gh[pousr]_[a-zA-Z0-9]{34,}|github_pat_[a-zA-Z0-9_]{35,}|AKIA[A-Z0-9]{16}|AIza[a-zA-Z0-9_-]{34,})',
    'embedded-credential': r'''(?i)\b(?:api[_-]?key|jwt[_-]?secret|client[_-]?secret|secret[_-]?key|access[_-]?token|password|private[_-]?key)["']?\s*[:=]\s*['"][A-Za-z0-9_+/=.!@#-]{16,}['"]''',
    'signed-token': r'eyJ[A-Za-z0-9_-]{10,}\.eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{20,}',
    'url-credentials': r'''https?://[A-Za-z0-9_]+:[^\s'"@/]{5,}@''',
}
def issue(p,kind):
    issues.append({'file':p.relative_to(root).as_posix(),'check':kind})

def check_ref(p,value):
    value=value.strip().strip("'\"")
    parsed=urlsplit(value)
    if parsed.scheme or parsed.netloc or not parsed.path or value.startswith('#'):
        return
    name=unquote(parsed.path)
    if name.startswith('/team-edition/'): name=name[len('/team-edition'):]
    target=(dist/name.lstrip('/') if name.startswith('/') else p.parent/name).resolve()
    checked['staticReferences']+=1
    if not target.is_relative_to(dist) or not target.is_file():
        issue(p,'missing-static-reference')

class Entry(HTMLParser):
    def __init__(self,p):
        super().__init__()
        self.p=p
        self.tags=set()
        self.bases=[]
    def handle_starttag(self,tag,attrs):
        props=dict(attrs)
        if tag=='base':self.bases.append(props.get('href'))
        if tag=='title':self.tags.add('title')
        if tag=='meta' and props.get('name')=='robots' and 'noindex' in props.get('content',''):self.tags.add('noindex')
        if tag=='meta' and props.get('name')=='description' and props.get('content'):self.tags.add('description')
        if tag=='link' and props.get('rel')=='icon':self.tags.add('icon')
        if tag in ['script','link','img']:
            check_ref(self.p,props.get('src') or props.get('href') or '')
        if tag=='img' and 'alt' not in props:issue(self.p,'missing-alt')

if not (dist/'robots.txt').is_file():issue(dist/'robots.txt','robots')
for entry in ('index.html','team-index.html'):
    path=dist/entry
    if not path.is_file():
        issue(path,'missing-entry')
        continue
    parser=Entry(path)
    parser.feed(path.read_text(encoding='utf-8-sig'))
    base='/' if entry=='index.html' else '/team-edition/'
    if parser.bases!=[base]:issue(path,'invalid-entry-base')
    for tag in {'title','description','noindex','icon'}-parser.tags:issue(path,tag)

routes = (web/'src/router/index.ts').read_text(encoding='utf-8-sig')
known = set(re.findall(r"\bname:\s*['\"]([a-zA-Z0-9_-]+)['\"]", routes))
if not re.search(r"""path:\s*['"]hosts/:id['"]""",routes):issue(web/'src/router/index.ts','missing-host-detail-route')
named_link = re.compile(r"(?::to\s*=\s*['\"]\s*|router\??\.(?:push|replace|resolve)\(\s*)\{\s*name:\s*['\"]([a-zA-Z0-9_-]+)['\"]")
for folder in [web/'src',dist]:
    for p in sorted(folder.rglob('*')):
        if not p.is_file() or p.name.endswith(('.test.ts','.spec.ts')):continue
        if folder==dist:
            checked['files']+=1
            if p.name.startswith('.env') or p.suffix.lower() in {'.pem','.key','.p12','.jks','.map','.sql','.log'}:
                issue(p,'sensitive-build-input')
        if p.suffix.lower() not in {'.ts','.vue','.js','.mjs','.json','.html','.css','.svg','.txt','.xml'}:continue
        checked['textFiles']+=1
        content=p.read_text(encoding='utf-8-sig')
        for name,pattern in patterns.items():
            if re.search(pattern,content):issue(p,name)
        if folder==web/'src':
            for route in named_link.findall(content):
                checked['namedLinks']+=1
                if route not in known:issue(p,'unknown-route-name')
        if p.suffix=='.vue':
            for tag in re.findall(r'<img\b[^>]*>',content,re.I|re.S):
                checked['imageTags']+=1
                if not re.search(r'\balt\s*=',tag):issue(p,'missing-alt')
        if folder==dist and p.suffix=='.css':
            for item in re.findall(r'url\(([^()]+)\)',content):check_ref(p,item)
        if folder==dist and p.suffix=='.js':
            # Vite 的懒加载、预载资源表和 new URL(...,import.meta.url) 可以使用模板字符串。
            for ref in re.findall(r"""[\x22\x27\x60]((?:\.\.?/|/|/team-edition/)?assets/[a-zA-Z0-9_.@/-]+\.(?:js|css|svg|png|webp|woff2?|ico|gif|jpg|wasm)(?:[?#][^"\x27\x60\s]*)?)[\x22\x27\x60]""",content):
                check_ref(dist/'index.html' if ref.startswith('assets/') else p,ref)
            for ref in re.findall(r"""(?:import\s*\(|new URL\s*\()\s*[\x22\x27\x60]((?:\.\.?/|/)[^"\x27\x60$\\\s]+\.(?:m?js|css|svg|png|webp|woff2?|ico|gif|jpg|wasm)(?:[?#][^"\x27\x60\s]*)?)[\x22\x27\x60]""",content):
                check_ref(p,ref)
            for item in re.findall(r'''["'](\./[A-Za-z0-9_.-]+-[A-Za-z0-9_-]{8}\.(?:js|css|webp|woff2|svg))["']''',content):
                check_ref(p,item)
print(json.dumps(dict(checked=checked,issues=issues),ensure_ascii=False,indent=2))
sys.exit(1 if issues else 0)
