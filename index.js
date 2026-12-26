// @ts-check
import {AppRegistry, DeviceEventEmitter, Image} from 'react-native';
import {PluginManager} from 'sn-plugin-lib';
import {version} from 'sn-plugin-lib/package.json';
import App from './src/App';
import {localeFromHostLang} from './src/i18n';
import {host, PrintLayout, DOCUMENT_PRINT_BUTTON_EVENT, PAGE_GRID_BUTTON_EVENT} from './src/native';

AppRegistry.registerComponent('me_laumss_docucraft', () => App);

/** @param {Promise<boolean>} result */
function observe(result) {
  Promise.resolve(result).catch(error => console.warn('DocuCraft host call failed', error));
}

/** @type {Map<number, boolean>} */
const buttonStates = new Map();

/**
 * @param {number} id
 * @param {string} name
 * @param {string[]} apps
 * @param {number} asset
 * @param {import('./src/native').ButtonEvent} event
 */
function button(id, name, apps, asset, event) {
  const enabled = event?.enabled === true;
  if (buttonStates.get(id) === enabled) return;
  buttonStates.set(id, enabled);
  const result = enabled ? host.registerButtonRes(1, apps, {
    id, name, icon: Image.resolveAssetSource(asset).uri,
    showType: 1, regionType: 2, regionWidth: 0, regionHeight: 0,
  }) : host.unregisterButtonRes(id);
  observe(Promise.resolve(result).then(ok => {
    if (ok === false && buttonStates.get(id) === enabled) buttonStates.delete(id);
    return ok;
  }, error => {
    if (buttonStates.get(id) === enabled) buttonStates.delete(id);
    throw error;
  }));
}

/** @param {import('./src/native').ButtonEvent} event */
const pages = event => button(300, 'Pages', ['DOC'], require('./assets/ic_pages.png'), event);

const printIcon = require('./assets/ic_print.png');
/** @param {import('./src/native').ButtonEvent} event */
const documentPrint = event => button(400, 'Print', ['DOC'], printIcon, event);

DeviceEventEmitter.addListener(DOCUMENT_PRINT_BUTTON_EVENT, documentPrint);
DeviceEventEmitter.addListener(PAGE_GRID_BUTTON_EVENT, pages);
DeviceEventEmitter.addListener('plugin_event_lang', data => PrintLayout.setLocale(localeFromHostLang(data)));
DeviceEventEmitter.addListener('plugin_life', data => {
  const state = data?.data?.state;
  if (Number.isInteger(state)) {
    PrintLayout.onPluginLifeState(state);
  }
});
DeviceEventEmitter.addListener('plugin_button_event', data => {
  switch (data?.id) {
    case 100: observe(PrintLayout.showPanel()); break;
    case 200: observe(PrintLayout.showDocumentConversion()); break;
    case 400: observe(PrintLayout.showDocumentPrint()); break;
    case 300: observe(PrintLayout.showPageGrid()); break;
  }
});

host.reportSdkVersion(version);
PluginManager.init();
button(200, 'Convert', ['NOTE', 'DOC'], require('./assets/ic_conversion.png'), {enabled: true});
button(100, 'Print', ['NOTE'], printIcon, {enabled: true});
documentPrint({enabled: false});
pages({enabled: false});
observe(PluginManager.registerConfigButton());
PluginManager.registerConfigButtonListener({onClick: () => observe(PrintLayout.showSettings())});
