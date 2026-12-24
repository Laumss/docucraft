import React from 'react';
import {requireNativeComponent, type ViewProps} from 'react-native';

const Surface = requireNativeComponent<ViewProps>('HardcopySurfaceView');

export default function App(): React.JSX.Element {
  return <Surface style={{flex: 1}} />;
}
