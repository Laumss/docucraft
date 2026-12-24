import {NativeModules, TurboModuleRegistry, type TurboModule} from 'react-native';

export interface PrintLayoutSpec extends TurboModule {
  readonly printingEnabled: boolean;
  showDocumentPrint(): Promise<boolean>;
  showPanel(): Promise<boolean>;
  showDocumentConversion(): Promise<boolean>;
  showPageGrid(): Promise<boolean>;
  showSettings(): Promise<boolean>;
  setLocale(loc: string): void;
  onPluginLifeState(state: number): void;
}

interface HostButtons extends TurboModule {
  reportSdkVersion(version: string): void;
  registerButtonRes(type: number, apps: string[], button: object): Promise<boolean>;
  unregisterButtonRes(id: number): Promise<boolean>;
}

export const DOCUMENT_PRINT_BUTTON_EVENT = 'docucraft_document_print_button';
export const PAGE_GRID_BUTTON_EVENT = 'docucraft_page_grid_button';
export type ButtonEvent = {enabled: boolean};

export const PrintLayout: PrintLayoutSpec =
  TurboModuleRegistry.get<PrintLayoutSpec>('PrintLayout') ?? NativeModules.PrintLayout;
export const host: HostButtons =
  TurboModuleRegistry.get<HostButtons>('NativePluginManager') ?? NativeModules.NativePluginManager;
