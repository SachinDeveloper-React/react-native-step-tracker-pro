module.exports = {
  dependency: {
    platforms: {
      android: {
        sourceDir: 'android',
        packageImportPath: 'import com.steptrackerpro.StepTrackerProPackage;',
        packageInstance: 'new StepTrackerProPackage()',
      },
      // No iOS code here: react-native-step-tracker-pro-ios is the iOS
      // implementation, and registers the same native module.
      ios: null,
    },
  },
};
