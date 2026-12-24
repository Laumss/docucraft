const mockButtons = new Map();
const mockHost = {
  registerButtonRes: jest.fn((type, apps, button) => mockButtons.set(button.id, apps)),
  unregisterButtonRes: jest.fn(id => mockButtons.delete(id)),
  reportSdkVersion: jest.fn(),
};
const mockBridge = {
  showPanel: jest.fn(),
  showDocumentPrint: jest.fn(),
  showDocumentConversion: jest.fn(),
  showPageGrid: jest.fn(),
  showSettings: jest.fn(),
  setLocale: jest.fn(),
  onPluginLifeState: jest.fn(),
};
const mockEvents = new Map();
const mockConfig = {
  init: jest.fn(),
  registerConfigButton: jest.fn(),
  registerConfigButtonListener: jest.fn(),
};
const mockRegistry = {registerComponent: jest.fn()};
jest.mock('sn-plugin-lib', () => ({PluginManager: mockConfig}));
jest.mock('react-native', () => ({
  AppRegistry: mockRegistry,
  DeviceEventEmitter: {addListener: (name, listener) => mockEvents.set(name, listener)},
  Image: {resolveAssetSource: uri => ({uri})},
  TurboModuleRegistry: {get: name => name === 'PrintLayout' ? mockBridge : mockHost},
  requireNativeComponent: name => name,
}));

beforeAll(() => require('../../index'));

test('registers Print for notes at startup alongside Convert and Config', () => {
  expect(mockRegistry.registerComponent).toHaveBeenCalledWith('me_laumss_docucraft', expect.any(Function));
  expect(mockHost.reportSdkVersion).toHaveBeenCalledWith(require('sn-plugin-lib/package.json').version);
  expect(mockConfig.registerConfigButton).toHaveBeenCalledTimes(1);
  expect(mockButtons.get(100)).toEqual(['NOTE']);
  expect(mockButtons.get(200)).toEqual(['NOTE', 'DOC']);
  expect(mockButtons.has(300)).toBe(false);
  expect(mockHost.unregisterButtonRes).not.toHaveBeenCalledWith(100);
});

test('page grid changes leave the note print button registered once', () => {
  const pages = mockEvents.get('docucraft_page_grid_button');
  for (const enabled of [true, true, false, false]) {
    pages({enabled});
    expect(mockButtons.has(300)).toBe(enabled);
    expect(mockButtons.get(100)).toEqual(['NOTE']);
  }
  for (const id of [100, 200, 300]) {
    expect(mockHost.registerButtonRes.mock.calls.filter(([, , button]) => button.id === id)).toHaveLength(1);
  }
});

test('routes host commands and ignores unrelated button IDs and invalid lifecycle states', () => {
  for (const id of [100, 200, 300, 400, 999]) {
    mockEvents.get('plugin_button_event')({id});
  }
  mockConfig.registerConfigButtonListener.mock.calls[0][0].onClick();
  for (const method of ['showPanel', 'showDocumentConversion', 'showPageGrid', 'showSettings', 'showDocumentPrint']) {
    expect(mockBridge[method]).toHaveBeenCalledTimes(1);
  }
  const life = mockEvents.get('plugin_life');
  life({data: {state: 2}});
  life({data: {state: '2'}});
  expect(mockBridge.onPluginLifeState.mock.calls).toEqual([[2]]);
});

test('maps host language payloads to the four supported locales', () => {
  const change = mockEvents.get('plugin_event_lang');
  for (const value of ['zh-CN', {lang: 'zh_TW'}, {language: 'ja-JP'}, 'fr']) {
    change(value);
  }
  expect(mockBridge.setLocale.mock.calls.slice(-4)).toEqual([['zh'], ['zh-TW'], ['ja'], ['en']]);
});

test('PDF print uses the note icon and only registers for DOC when enabled', () => {
  const toggle = mockEvents.get('docucraft_document_print_button');
  expect(mockButtons.has(400)).toBe(false);
  toggle({enabled: true});
  toggle({enabled: true});
  expect(mockButtons.get(400)).toEqual(['DOC']);
  const registrations = id => mockHost.registerButtonRes.mock.calls
    .map(([, , button]) => button).filter(button => button.id === id);
  expect(registrations(400)).toEqual([expect.objectContaining({
    name: 'Print', icon: registrations(100)[0].icon,
  })]);
  toggle({enabled: false});
  expect(mockButtons.has(400)).toBe(false);
  expect(mockButtons.get(100)).toEqual(['NOTE']);
});
