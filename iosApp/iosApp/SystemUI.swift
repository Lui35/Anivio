import AVFoundation
import Combine
import UIKit
import ComposeApp

@MainActor
final class SystemUI: ObservableObject {
    static let shared = SystemUI()

    private init() {}

    private(set) weak var activePlayer: UIViewController?
    @Published private(set) var isPlayerImmersive = false
    @Published private(set) var pictureInPictureMessage: String?
    private var localizedPictureInPictureMessage: String?

    func playerDidBecomeVisible(_ player: UIViewController) {
        guard activePlayer !== player else { return }
        activePlayer = player
        localizedPictureInPictureMessage = LocalizedUiTextKt.localizedPlayerPictureInPicture()
        pictureInPictureMessage = nil
        isPlayerImmersive = true
        refresh()
    }

    func playerDidBecomeHidden(_ player: UIViewController) {
        guard activePlayer === player || activePlayer == nil else { return }
        activePlayer = nil
        localizedPictureInPictureMessage = nil
        isPlayerImmersive = false
        pictureInPictureMessage = nil
        refresh()
    }

    func setPictureInPicturePlaceholder(_ player: UIViewController, visible: Bool) {
        guard activePlayer === player else { return }
        pictureInPictureMessage = visible ? localizedPictureInPictureMessage : nil
    }

    private func refresh() {
        for scene in UIApplication.shared.connectedScenes {
            guard let windowScene = scene as? UIWindowScene else { continue }
            for window in windowScene.windows {
                guard let root = window.rootViewController else { continue }
                markNeedsUpdate(root)
            }
        }
    }

    private func markNeedsUpdate(_ controller: UIViewController) {
        controller.setNeedsUpdateOfHomeIndicatorAutoHidden()
        controller.setNeedsUpdateOfScreenEdgesDeferringSystemGestures()
        controller.setNeedsStatusBarAppearanceUpdate()

        for child in controller.children {
            markNeedsUpdate(child)
        }
        if let presented = controller.presentedViewController {
            markNeedsUpdate(presented)
        }
    }
}

enum CompanionQrBridgeRegistration {
    static func register() {
        CompanionQrBridgeRegistry.shared.register(bridge: CompanionQrBridgeImpl())
    }
}

private final class CompanionQrBridgeImpl: NSObject, CompanionQrBridge {
    private var isPresenting = false

    func presentScanner(onScanned: @escaping (String) -> Void, onDismiss: @escaping () -> Void) {
        DispatchQueue.main.async { [weak self] in
            guard let self else {
                onDismiss()
                return
            }
            guard !self.isPresenting, let host = Self.topViewController() else {
                onDismiss()
                return
            }
            self.isPresenting = true

            let finishDismiss = {
                self.isPresenting = false
                onDismiss()
            }
            let finishScanned: (String) -> Void = { code in
                self.isPresenting = false
                onScanned(code)
            }

            switch AVCaptureDevice.authorizationStatus(for: .video) {
            case .authorized:
                self.showScanner(from: host, onScanned: finishScanned, onDismiss: finishDismiss)
            case .notDetermined:
                AVCaptureDevice.requestAccess(for: .video) { granted in
                    DispatchQueue.main.async {
                        if granted {
                            self.showScanner(from: host, onScanned: finishScanned, onDismiss: finishDismiss)
                        } else {
                            self.showPermissionAlert(from: host, onDismiss: finishDismiss)
                        }
                    }
                }
            default:
                self.showPermissionAlert(from: host, onDismiss: finishDismiss)
            }
        }
    }

    private func showScanner(
        from host: UIViewController,
        onScanned: @escaping (String) -> Void,
        onDismiss: @escaping () -> Void
    ) {
        let scanner = CompanionQrScannerViewController(onScanned: onScanned, onDismiss: onDismiss)
        scanner.modalPresentationStyle = .fullScreen
        host.present(scanner, animated: true)
    }

    private func showPermissionAlert(from host: UIViewController, onDismiss: @escaping () -> Void) {
        let alert = UIAlertController(
            title: "Camera Access Needed",
            message: "Enable Camera permission for Anivio in iOS Settings, or use Paste Link or IP instead.",
            preferredStyle: .alert
        )
        alert.addAction(UIAlertAction(title: "Settings", style: .default) { _ in
            if let url = URL(string: UIApplication.openSettingsURLString) {
                UIApplication.shared.open(url)
            }
            onDismiss()
        })
        alert.addAction(UIAlertAction(title: "Cancel", style: .cancel) { _ in
            onDismiss()
        })
        host.present(alert, animated: true)
    }

    private static func topViewController() -> UIViewController? {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        let root = scenes
            .flatMap { $0.windows }
            .first(where: { $0.isKeyWindow })?.rootViewController
            ?? scenes.flatMap { $0.windows }.first?.rootViewController
        var current = root
        while let presented = current?.presentedViewController {
            current = presented
        }
        return current
    }
}

private final class CompanionQrScannerViewController: UIViewController, AVCaptureMetadataOutputObjectsDelegate, UIAdaptivePresentationControllerDelegate {
    private let onScanned: (String) -> Void
    private let onDismiss: () -> Void
    private let session = AVCaptureSession()
    private let sessionQueue = DispatchQueue(label: "AnivioQrScannerSession", qos: .userInitiated)
    private var previewLayer: AVCaptureVideoPreviewLayer?
    private let reticleView = UIView()
    private let hintLabel = UILabel()
    private let closeButton = UIButton(type: .system)
    private var hasCompleted = false

    init(onScanned: @escaping (String) -> Void, onDismiss: @escaping () -> Void) {
        self.onScanned = onScanned
        self.onDismiss = onDismiss
        super.init(nibName: nil, bundle: nil)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .black
        presentationController?.delegate = self
        setupCapture()
        setupOverlay()
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        sessionQueue.async { [weak self] in
            guard let self, !self.session.isRunning else { return }
            self.session.startRunning()
        }
    }

    override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)
        stopSession()
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        previewLayer?.frame = view.bounds
        let boxSize: CGFloat = min(250, min(view.bounds.width, view.bounds.height) * 0.68)
        reticleView.frame = CGRect(
            x: (view.bounds.width - boxSize) / 2,
            y: (view.bounds.height - boxSize) / 2,
            width: boxSize,
            height: boxSize
        )
        hintLabel.frame = CGRect(
            x: 24,
            y: reticleView.frame.maxY + 20,
            width: view.bounds.width - 48,
            height: 44
        )
        let safeTop = view.safeAreaInsets.top
        closeButton.frame = CGRect(x: view.bounds.width - 96, y: safeTop + 12, width: 80, height: 36)
    }

    private func setupCapture() {
        guard let device = AVCaptureDevice.default(for: .video),
              let input = try? AVCaptureDeviceInput(device: device),
              session.canAddInput(input) else {
            return
        }
        if device.isFocusModeSupported(.continuousAutoFocus) {
            try? device.lockForConfiguration()
            device.focusMode = .continuousAutoFocus
            if device.isAutoFocusRangeRestrictionSupported {
                device.autoFocusRangeRestriction = .near
            }
            device.unlockForConfiguration()
        }
        session.addInput(input)

        let output = AVCaptureMetadataOutput()
        if session.canAddOutput(output) {
            session.addOutput(output)
            output.setMetadataObjectsDelegate(self, queue: .main)
            if output.availableMetadataObjectTypes.contains(.qr) {
                output.metadataObjectTypes = [.qr]
            }
        }

        let layer = AVCaptureVideoPreviewLayer(session: session)
        layer.videoGravity = .resizeAspectFill
        layer.frame = view.bounds
        view.layer.addSublayer(layer)
        previewLayer = layer
    }

    private func setupOverlay() {
        reticleView.isUserInteractionEnabled = false
        reticleView.layer.borderColor = UIColor.systemBlue.cgColor
        reticleView.layer.borderWidth = 3
        reticleView.layer.cornerRadius = 16
        reticleView.backgroundColor = .clear
        view.addSubview(reticleView)

        hintLabel.text = "Point camera at the QR code shown on your PC"
        hintLabel.textColor = .white
        hintLabel.font = .systemFont(ofSize: 15, weight: .semibold)
        hintLabel.textAlignment = .center
        hintLabel.numberOfLines = 2
        hintLabel.backgroundColor = UIColor.black.withAlphaComponent(0.55)
        hintLabel.layer.cornerRadius = 10
        hintLabel.clipsToBounds = true
        view.addSubview(hintLabel)

        closeButton.setTitle("Cancel", for: .normal)
        closeButton.setTitleColor(.white, for: .normal)
        closeButton.titleLabel?.font = .systemFont(ofSize: 15, weight: .semibold)
        closeButton.backgroundColor = UIColor.black.withAlphaComponent(0.65)
        closeButton.layer.cornerRadius = 18
        closeButton.addTarget(self, action: #selector(handleCancel), for: .touchUpInside)
        view.addSubview(closeButton)
    }

    private func stopSession() {
        sessionQueue.async { [weak self] in
            guard let self, self.session.isRunning else { return }
            self.session.stopRunning()
        }
    }

    @objc private func handleCancel() {
        guard !hasCompleted else { return }
        hasCompleted = true
        stopSession()
        dismiss(animated: true) { [onDismiss] in
            onDismiss()
        }
    }

    func presentationControllerDidDismiss(_ presentationController: UIPresentationController) {
        guard !hasCompleted else { return }
        hasCompleted = true
        stopSession()
        onDismiss()
    }

    func metadataOutput(
        _ output: AVCaptureMetadataOutput,
        didOutput metadataObjects: [AVMetadataObject],
        from connection: AVCaptureConnection
    ) {
        guard !hasCompleted else { return }
        guard let qr = metadataObjects.first as? AVMetadataMachineReadableCodeObject,
              let value = qr.stringValue?.trimmingCharacters(in: .whitespacesAndNewlines),
              !value.isEmpty else {
            return
        }
        hasCompleted = true
        stopSession()
        dismiss(animated: true) { [onScanned] in
            onScanned(value)
        }
    }
}
