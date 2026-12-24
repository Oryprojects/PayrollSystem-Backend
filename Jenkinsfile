pipeline {
    agent any
 
    options {
        disableConcurrentBuilds()
        buildDiscarder(logRotator(numToKeepStr: '15'))
        timeout(time: 45, unit: 'MINUTES')
    }
 
    triggers { githubPush() }
 
    environment {
        IMAGE      = 'oryprojectsdocker/ofps-backend'
        DEPLOYMENT = 'ofps-backend'
    }
 
    stages {
        stage('Build JAR') {
            steps {
                sh '''
                    mkdir -p "$HOME/.m2"
                    docker run --rm \
                        -u "$(id -u):$(id -g)" \
                        -e MAVEN_CONFIG=/var/maven/.m2 \
                        -v "$HOME/.m2:/var/maven/.m2" \
                        -v "$WORKSPACE:/app" -w /app \
                        maven:3.9-eclipse-temurin-17 \
                        mvn -B -Duser.home=/var/maven clean package -DskipTests
                '''
            }
        }
 
        stage('Build image') {
            steps {
                sh 'docker build --pull -t $IMAGE:latest -t $IMAGE:$BUILD_NUMBER .'
            }
        }
 
        stage('Push to Docker Hub') {
            steps {
                withCredentials([usernamePassword(credentialsId: 'dockerhub',
                        usernameVariable: 'DH_USER', passwordVariable: 'DH_PASS')]) {
                    sh '''
                        echo "$DH_PASS" | docker login -u "$DH_USER" --password-stdin
                        docker push "$IMAGE:$BUILD_NUMBER"
                        docker push "$IMAGE:latest"
                    '''
                }
            }
        }
 
        stage('Deploy to k3s') {
            steps {
                withCredentials([file(credentialsId: 'k3s-kubeconfig', variable: 'KUBECONFIG')]) {
                    sh '''
                        kubectl rollout restart deployment/$DEPLOYMENT
                        kubectl rollout status deployment/$DEPLOYMENT --timeout=5m
                    '''
                }
            }
        }
    }
 
    post {
        always {
            sh 'docker logout || true'
            sh 'docker image prune -af --filter "until=72h" || true'
        }
    }
}
