const {getDefaultConfig, mergeConfig} = require('@react-native/metro-config');

module.exports = mergeConfig(getDefaultConfig(__dirname), {
  resolver: {
    blockList: /[/\\](legacy|third_party|build|\.cxx|\.gradle)[/\\]/,
  },
});
