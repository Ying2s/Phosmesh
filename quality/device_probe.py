"""ADB helpers for the manually-created, debug-owned third-stage fixture.

These are acceptance primitives, not a completed `device` quality gate. Calls may mutate
only the explicitly selected Dian test workspace; no app data clearing or broad storage access.
"""
import subprocess,xml.etree.ElementTree as ET,re,time,json

def adb(*args):return subprocess.check_output(['adb',*args],text=True,timeout=35)
def dump():
 adb('shell','uiautomator','dump','/sdcard/dian-window.xml')
 return ET.fromstring(adb('exec-out','cat','/sdcard/dian-window.xml'))
def center(n):
 a=list(map(int,re.findall(r'\d+',n.attrib['bounds'])));return str((a[0]+a[2])//2),str((a[1]+a[3])//2)
def click(text,scroll=False):
 for attempt in range(5 if scroll else 1):
  nodes=[n for n in dump().iter('node') if n.get('text')==text or n.get('content-desc')==text]
  if nodes:adb('shell','input','tap',*center(nodes[-1]));return
  if scroll:adb('shell','input','swipe','600','1650','600','550','400')
 raise AssertionError('Missing UI action: '+text)
def fill(index,value):
 n=[n for n in dump().iter('node') if n.get('class')=='android.widget.EditText'][index]
 adb('shell','input','tap',*center(n));adb('shell','input','keycombination','113','29');adb('shell','input','keyevent','KEYCODE_DEL');adb('shell','input','text',value.replace(' ','%s'))
def graph():return json.loads(adb('exec-out','run-as','com.dian.app','cat','files/workspace/.dian/graph.json'))
def texts():return [n.get('text') for n in dump().iter('node') if n.get('text')]
def wait_graph(predicate):
 deadline=time.monotonic()+25
 while time.monotonic()<deadline:
  g=graph()
  names=adb('exec-out','run-as','com.dian.app','ls','-a','files/workspace/.dian').splitlines()
  if predicate(g) and not any(name.startswith('pending.jsonl') for name in names):return g
  time.sleep(0.2)
 raise AssertionError('Timed out waiting for durable graph condition')
