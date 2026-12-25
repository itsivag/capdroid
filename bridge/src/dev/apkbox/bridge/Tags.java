package dev.apkbox.bridge;

/** Made from the NDK's NdkCameraMetadataTags.h and the names in android.hardware.camera2: camera settings, their numbers and types. */
final class Tags {
    /** section=name:NUMBERtype … with the types b(yte), i(nt), f(loat), l(ong), d(ouble) and r(ational). */
    static final String[] ALL = {
        "automotive=location:1e0000b",
        "automotive.lens=facing:1f0000b",
        "blackLevel=lock:160000b",
        "colorCorrection=mode:0b transform:1r gains:2f aberrationMode:3b availableAberrationModes:4b availableModes:70000000b "
            + "colorTemperature:70000001i colorTemperatureRange:70000002i colorTint:70000003i",
        "control=aeAntibandingMode:10000b aeExposureCompensation:10001i aeLock:10002b aeMode:10003b aeRegions:10004i "
            + "aeTargetFpsRange:10005i aePrecaptureTrigger:10006b afMode:10007b afRegions:10008i afTrigger:10009b awbLock:1000ab awbMode:1000bb "
            + "awbRegions:1000ci captureIntent:1000db effectMode:1000eb mode:1000fb sceneMode:10010b videoStabilizationMode:10011b "
            + "aeAvailableAntibandingModes:10012b aeAvailableModes:10013b aeAvailableTargetFpsRanges:10014i aeCompensationRange:10015i "
            + "aeCompensationStep:10016r afAvailableModes:10017b availableEffects:10018b availableSceneModes:10019b "
            + "availableVideoStabilizationModes:1001ab awbAvailableModes:1001bb maxRegions:1001ci aeState:1001fb afState:10020b awbState:10022b "
            + "aeLockAvailable:10024b awbLockAvailable:10025b availableModes:10026b postRawSensitivityBoostRange:10027i "
            + "postRawSensitivityBoost:10028i enableZsl:10029b afSceneChange:1002ab availableExtendedSceneModeMaxSizes:1002bi "
            + "availableExtendedSceneModeZoomRatioRanges:1002cf extendedSceneMode:1002db zoomRatioRange:1002ef zoomRatio:1002ff "
            + "settingsOverride:10034i availableSettingsOverrides:10035i autoframing:10037b autoframingAvailable:10038b autoframingState:10039b "
            + "lowLightBoostInfoLuminanceRange:1003af lowLightBoostState:1003bb aeAvailablePriorityModes:70000004b aePriorityMode:70000005b "
            + "aeRegionsSet:70000006b afRegionsSet:70000007b availableExtendedSceneModeCapabilities:70000008i "
            + "availableHighSpeedVideoConfigurations:70000009i availableHighSpeedVideoConfigurationsMaximumResolution:7000000ai "
            + "awbRegionsSet:7000000bb maxRegionsAe:7000000ci maxRegionsAf:7000000di maxRegionsAwb:7000000ei zoomMethod:7000000fb",
        "depth=availableDepthStreamConfigurations:190001i availableDepthMinFrameDurations:190002l availableDepthStallDurations:190003l "
            + "depthIsExclusive:190004b availableRecommendedDepthStreamConfigurations:190005i availableDynamicDepthStreamConfigurations:190006i "
            + "availableDynamicDepthMinFrameDurations:190007l availableDynamicDepthStallDurations:190008l "
            + "availableDepthStreamConfigurationsMaximumResolution:190009i availableDepthMinFrameDurationsMaximumResolution:19000al "
            + "availableDepthStallDurationsMaximumResolution:19000bl availableDynamicDepthStreamConfigurationsMaximumResolution:19000ci "
            + "availableDynamicDepthMinFrameDurationsMaximumResolution:19000dl availableDynamicDepthStallDurationsMaximumResolution:19000el",
        "distortionCorrection=mode:1b0000b availableModes:1b0001b",
        "edge=mode:30000b availableEdgeModes:30002b",
        "extension=currentType:70000010i nightModeIndicator:70000011i strength:70000012i",
        "flash=mode:40002b state:40005b strengthLevel:40006i singleStrengthMaxLevel:40007i singleStrengthDefaultLevel:40008i "
            + "torchStrengthMaxLevel:40009i torchStrengthDefaultLevel:4000ai",
        "flash.info=available:50000b strengthMaximumLevel:50002i strengthDefaultLevel:50003i",
        "heic=availableHeicStreamConfigurations:1c0000i availableHeicMinFrameDurations:1c0001l availableHeicStallDurations:1c0002l "
            + "availableHeicStreamConfigurationsMaximumResolution:1c0003i availableHeicMinFrameDurationsMaximumResolution:1c0004l "
            + "availableHeicStallDurationsMaximumResolution:1c0005l availableHeicUltraHdrMinFrameDurations:70000013l "
            + "availableHeicUltraHdrMinFrameDurationsMaximumResolution:70000014l availableHeicUltraHdrStallDurations:70000015l "
            + "availableHeicUltraHdrStallDurationsMaximumResolution:70000016l availableHeicUltraHdrStreamConfigurations:70000017i "
            + "availableHeicUltraHdrStreamConfigurationsMaximumResolution:70000018i",
        "hotPixel=mode:60000b availableHotPixelModes:60001b",
        "info=supportedHardwareLevel:150000b version:150001b deviceStateOrientations:150003l deviceId:70000019i "
            + "deviceStateSensorOrientationMap:7000001al deviceType:7000001bb sessionConfigurationQueryVersion:7000001ci",
        "jpeg=gpsCoordinates:70000d gpsProcessingMethod:70001b gpsTimestamp:70002l orientation:70003i quality:70004b "
            + "thumbnailQuality:70005b thumbnailSize:70006i availableThumbnailSizes:70007i gpsLocation:7000001di",
        "jpegr=availableJpegRStreamConfigurations:210000i availableJpegRMinFrameDurations:210001l availableJpegRStallDurations:210002l "
            + "availableJpegRStreamConfigurationsMaximumResolution:210003i availableJpegRMinFrameDurationsMaximumResolution:210004l "
            + "availableJpegRStallDurationsMaximumResolution:210005l",
        "led=availableLeds:7000001eb transmit:7000001fb",
        "lens=aperture:80000f filterDensity:80001f focalLength:80002f focusDistance:80003f opticalStabilizationMode:80004b facing:80005b "
            + "poseRotation:80006f poseTranslation:80007f focusRange:80008f state:80009b intrinsicCalibration:8000af poseReference:8000cb "
            + "distortion:8000df distortionMaximumResolution:8000ef intrinsicCalibrationMaximumResolution:8000ff radialDistortion:70000020f",
        "lens.info=availableApertures:90000f availableFilterDensities:90001f availableFocalLengths:90002f "
            + "availableOpticalStabilization:90003b hyperfocalDistance:90004f minimumFocusDistance:90005f shadingMapSize:90006i "
            + "focusDistanceCalibration:90007b",
        "logicalMultiCamera=physicalIds:1a0000b sensorSyncType:1a0001b activePhysicalId:1a0002b activePhysicalSensorCropRegion:1a0003i "
            + "additionalResults:70000021i",
        "noiseReduction=mode:a0000b availableNoiseReductionModes:a0002b",
        "quirks=partialResult:70000022b usePartialResult:70000023b",
        "reprocess=effectiveExposureFactor:70000024f maxCaptureStall:70000025i",
        "request=maxNumOutputStreams:c0006i pipelineDepth:c0009b pipelineMaxDepth:c000ab partialResultCount:c000bi "
            + "availableCapabilities:c000cb availableRequestKeys:c000di availableResultKeys:c000ei availableCharacteristicsKeys:c000fi "
            + "availableSessionKeys:c0010i availablePhysicalCameraRequestKeys:c0011i availableDynamicRangeProfilesMap:c0013l "
            + "availableColorSpaceProfilesMap:c0015l availableColorSpaceProfiles:70000026l availableDynamicRangeProfiles:70000027l "
            + "characteristicKeysNeedingPermission:70000028i frameCount:70000029i id:7000002ai maxNumInputStreams:7000002bi "
            + "maxNumOutputProc:7000002ci maxNumOutputProcStalling:7000002di maxNumOutputRaw:7000002ei "
            + "recommendedTenBitDynamicRangeProfile:7000002fl",
        "scaler=cropRegion:d0000i availableMaxDigitalZoom:d0004f availableStreamConfigurations:d000ai availableMinFrameDurations:d000bl "
            + "availableStallDurations:d000cl croppingType:d000db availableRecommendedStreamConfigurations:d000ei "
            + "availableRecommendedInputOutputFormatsMap:d000fi availableRotateAndCropModes:d0010b rotateAndCrop:d0011b "
            + "defaultSecureImageSize:d0012i physicalCameraMultiResolutionStreamConfigurations:d0013i "
            + "availableStreamConfigurationsMaximumResolution:d0014i availableMinFrameDurationsMaximumResolution:d0015l "
            + "availableStallDurationsMaximumResolution:d0016l multiResolutionStreamSupported:d0018b availableStreamUseCases:d001al "
            + "rawCropRegion:d001bi availableFormats:70000030i availableInputOutputFormatsMap:70000031i "
            + "availableInputOutputFormatsMapMaximumResolution:70000032i availableJpegMinDurations:70000033l availableJpegSizes:70000034i "
            + "availableProcessedMinDurations:70000035l availableProcessedSizes:70000036i concurrentMultiResolutionFormats:70000037i "
            + "cropRegionSet:70000038b mandatoryConcurrentStreamCombinations:70000039i mandatoryMaximumResolutionStreamCombinations:7000003ai "
            + "mandatoryPreviewStabilizationOutputStreamCombinations:7000003bi mandatoryStreamCombinations:7000003ci "
            + "mandatoryTenBitOutputStreamCombinations:7000003di mandatoryUseCaseStreamCombinations:7000003ei "
            + "multiResolutionStreamConfigurationMap:7000003fi streamConfigurationMap:70000040i streamConfigurationMapMaximumResolution:70000041i",
        "sensor=exposureTime:e0000l frameDuration:e0001l sensitivity:e0002i referenceIlluminant1:e0003b referenceIlluminant2:e0004b "
            + "calibrationTransform1:e0005r calibrationTransform2:e0006r colorTransform1:e0007r colorTransform2:e0008r forwardMatrix1:e0009r "
            + "forwardMatrix2:e000ar blackLevelPattern:e000ci maxAnalogSensitivity:e000di orientation:e000ei timestamp:e0010l "
            + "neutralColorPoint:e0012r noiseProfile:e0013d greenSplit:e0016f testPatternData:e0017i testPatternMode:e0018i "
            + "availableTestPatternModes:e0019i rollingShutterSkew:e001al opticalBlackRegions:e001bi dynamicBlackLevel:e001cf "
            + "dynamicWhiteLevel:e001di pixelMode:e0020b rawBinningFactorUsed:e0021b readoutTimestamp:70000042b",
        "sensor.info=activeArraySize:f0000i sensitivityRange:f0001i colorFilterArrangement:f0002b exposureTimeRange:f0003l "
            + "maxFrameDuration:f0004l physicalSize:f0005f pixelArraySize:f0006i whiteLevel:f0007i timestampSource:f0008b "
            + "lensShadingApplied:f0009b preCorrectionActiveArraySize:f000ai activeArraySizeMaximumResolution:f000bi "
            + "pixelArraySizeMaximumResolution:f000ci preCorrectionActiveArraySizeMaximumResolution:f000di binningFactor:f000ei",
        "shading=mode:100000b availableModes:100002b",
        "sharedSession=colorSpace:70000043b configuration:70000044i outputConfigurations:70000045i",
        "statistics=faceDetectMode:110000b hotPixelMapMode:110003b faceIds:110004i faceLandmarks:110005i faceRectangles:110006i "
            + "faceScores:110007b lensShadingMap:11000bf sceneFlicker:11000eb hotPixelMap:11000fi lensShadingMapMode:110010b oisDataMode:110011b "
            + "oisTimestamps:110012l lensIntrinsicTimestamps:110015l lensIntrinsicSamples:110016f faces:70000046i "
            + "lensIntrinsicsSamples:70000047i lensShadingCorrectionMap:70000048i oisSamples:70000049i oisXShifts:7000004af oisYShifts:7000004bf "
            + "predictedColorGains:7000004cf predictedColorTransform:7000004dr",
        "statistics.info=availableFaceDetectModes:120000b maxFaceCount:120002i availableHotPixelMapModes:120006b "
            + "availableLensShadingMapModes:120007b availableOisDataModes:120008b",
        "sync=frameNumber:170000l maxLatency:170001i",
        "tonemap=curveBlue:130000f curveGreen:130001f curveRed:130002f mode:130003b maxCurvePoints:130004i availableToneMapModes:130005b "
            + "gamma:130006f presetCurve:130007b curve:7000004ei",
    };
}
